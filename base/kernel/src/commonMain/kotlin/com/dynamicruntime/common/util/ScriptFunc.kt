package com.dynamicruntime.common.util

import com.dynamicruntime.common.annotation.KdrPrivate
import kotlin.math.abs
import kotlin.time.Instant

/** Built-in function names for the `${...}` grammar; each name matches its value. */
@Suppress("ConstPropertyName")
object SFN {
    const val upper = "upper"
    const val lower = "lower"
    const val trim = "trim"
    const val contains = "contains"
    const val count = "count"
    const val abs = "abs"
    const val formatDate = "formatDate"
    const val formatDay = "formatDay"
    const val formatNumber = "formatNumber"
    const val currency = "currency"
    const val round = "round"
}

/**
 * The styles `formatDate(x, style)` takes (issue #1321), each read against the evaluation's [ScriptEnv]. With no style
 * it writes the UTC system timestamp, as it always has.
 */
@Suppress("ConstPropertyName")
object SDSTY {
    /** `12m ago`, `in 3h`, the day alone from 48 hours on: the table's rule ([relativeTimeText]). */
    const val relative = "relative"

    /** The date and time in the zone, labeled: `Oct 17, 2026, 5:00 PM CT` ([momentText]). */
    const val moment = "moment"

    /** The day alone in the zone, `2026-10-17`, as `formatDay` writes it ([zonedDayText]). */
    const val day = "day"

    /** Every style, in the order a refusal lists them. */
    val all: List<String> = listOf(relative, moment, day)
}

/**
 * One callable built-in: how many arguments it takes, and what it does with them.
 *
 * The arity is data rather than a check inside [invoke] so the **parser** can enforce it -- which is what lets
 * `/operator/fragments/check` reject `upper()` or a misspelled `uppr(x)` with no data at hand. A wrong-arity
 * call caught at render time would be a 500 in front of a user; caught at parse time it is a boot failure in
 * dev and a line in a check report everywhere else.
 */
@KdrPrivate
class ScriptFunction(
    val name: String,
    val minArgs: Int,
    val maxArgs: Int,
    /**
     * What the function does, for whoever writes an expression (issue #1560): the expressions reference is made from
     * this, [args], and the example, so a function cannot be added without saying them. Written for a configurer, not
     * a developer; the KDoc and comments here are for the developer.
     */
    val description: String,
    /** Its arguments' names, as the reference writes a call: those past [minArgs] are optional. */
    val args: List<String>,
    /** A call the reference shows, with literal arguments, and [exampleResult] what it renders to. A test runs it. */
    val example: String,
    val exampleResult: String,
    /**
     * Checks the call's arguments as parsed, before any data (issue #1321) -- for an argument whose literal value can
     * be wrong in itself, such as `formatDate`'s style. Throws, as the arity check does; null checks nothing.
     */
    val checkArgs: ((ScriptState, List<ScriptNode>) -> Unit)? = null,
    /** Whether it answers yes or no (issue #2053), so a call can be a test by itself ([ScriptExpression.canBeTrue]). */
    val answersYesNo: Boolean = false,
    /** Whether it reads the evaluation's [ScriptEnv], its zone or its now (issue #2126), and not only its arguments. */
    val readsEnv: Boolean = false,
    val invoke: (ScriptState, List<Any?>) -> Any?,
)

/**
 * The functions a template may call. A **fixed table**, deliberately not a registry a deployment can extend:
 * a template is content, and letting content call arbitrary code is a much larger decision than adding a way
 * to upper-case a name. A registry is the obvious follow-on once this set proves too small, and nothing here
 * forecloses it.
 *
 * Every one of these is **pure** -- it transforms its arguments and returns a value, with no I/O and no side
 * effects -- and every one behaves identically on JVM and Kotlin/JS, which is the standing requirement for kernel
 * code and the reason the date functions format in the kernel rather than through any platform formatter. The date
 * functions also read the evaluation's [ScriptEnv] (issue #1321), its zone and now, which the caller hands in: pure
 * over their arguments and that.
 *
 * Argument types follow the rules the operators settled: a kind is a kind. `upper(42)` is a type mismatch
 * rather than `"42"`, for the same reason `"3" * 2` is -- the error names the value and says where it came
 * from, instead of quietly making the template look like it worked.
 */
@KdrPrivate
val scriptFunctions: Map<String, ScriptFunction> = listOf(
    ScriptFunction(
        SFN.upper, 1, 1, "The text in capital letters.", listOf("text"), "upper(\"ada\")", "ADA",
    ) { state, args -> textArg(state, SFN.upper, args[0]).uppercase() },
    ScriptFunction(
        SFN.lower, 1, 1, "The text in small letters.", listOf("text"), "lower(\"ADA\")", "ada",
    ) { state, args -> textArg(state, SFN.lower, args[0]).lowercase() },
    ScriptFunction(
        SFN.trim, 1, 1, "The text without the spaces at its ends.", listOf("text"), "trim(\"  ada \")", "ada",
    ) { state, args -> textArg(state, SFN.trim, args[0]).trim() },
    // Whether the first text holds the second, as written (issue #1430): `contains(approvedByName, "@")` is how a
    // template tells an email from a name, so its author decides what a reader is shown. Text only; a list can be
    // added when somebody wants one.
    ScriptFunction(
        SFN.contains, 2, 2, "Whether the text holds the part, exactly as written.", listOf("text", "part"),
        "contains(\"ada@acme.test\", \"@\")", "true", answersYesNo = true,
    ) { state, args ->
        textArg(state, SFN.contains, args[0]).contains(textArg(state, SFN.contains, args[1]))
    },
    // Counts what has a size: the characters of a string, the entries of a list or an object. Returns a Long
    // so it lands in the same numeric world as a literal and can be compared and pluralized against.
    ScriptFunction(
        SFN.count, 1, 1, "How many characters text has, or how many entries a list or an object has.", listOf("value"),
        "count(\"talk\")", "4",
    ) { state, args ->
        when (val v = args[0]) {
            is String -> v.length.toLong()
            is Collection<*> -> v.size.toLong()
            is Map<*, *> -> v.size.toLong()
            else -> throw mkFuncTypeError(state, SFN.count, v, "text, a list or an object")
        }
    },
    ScriptFunction(SFN.abs, 1, 1, "The number without its sign.", listOf("number"), "abs(-3)", "3") { state, args ->
        when (val n = numOf(args[0])) {
            is Long -> abs(n)
            is Double -> abs(n)
            else -> throw mkFuncTypeError(state, SFN.abs, args[0], "a number")
        }
    },
    // Dates arrive as an Instant from Kotlin or as an ISO string from JSON, and both are legitimate -- so both
    // are accepted, and anything else is named as the mismatch it is.
    ScriptFunction(
        SFN.formatDate, 1, 2,
        "A date and time as text. With no style, the system's own form, in UTC. With a style: \"relative\" for how long " +
            "ago or ahead it is (12m ago, in 3h, or the day from 48 hours on), \"moment\" for the date and time in the " +
            "page's time zone, labeled, or \"day\" for the day there.",
        listOf("date", "style"), "formatDate(\"2026-10-17T21:48:00Z\")", "2026-10-17T21:48:00.000Z",
        checkArgs = ::checkDateStyleLiteral, readsEnv = true,
    ) { state, args ->
        val at = instantArg(state, SFN.formatDate, args[0])
        if (args.size < 2) return@ScriptFunction at.formatDate()
        val env = state.envOrDefault
        when (val style = args[1]) {
            SDSTY.relative -> relativeTimeText(at, env.now, env.zone)
            SDSTY.moment -> momentText(at, env.zone)
            SDSTY.day -> zonedDayText(at, env.zone)
            // A computed style that is not one: a literal one was refused at the parse.
            else -> throw mkStyleError(state, style)
        }
    },
    ScriptFunction(
        SFN.formatDay, 1, 1, "The day a date and time falls on in the page's time zone, written yyyy-MM-dd.", listOf("date"),
        "formatDay(\"2026-10-17T21:48:00Z\")", "2026-10-17", readsEnv = true,
    ) { state, args ->
        zonedDayText(instantArg(state, SFN.formatDay, args[0]), state.envOrDefault.zone)
    },
    // Numbers as a person reads them (issue #1322): grouped, and to a fixed number of decimals when asked. A unit is
    // ordinary text after the call.
    ScriptFunction(
        SFN.formatNumber, 1, 2,
        "A number as a person reads it: grouped by thousands, and to that many decimals when a count is given.",
        listOf("number", "decimals"), "formatNumber(1234.5, 2)", "1,234.50",
        checkArgs = decimalsLiteralCheck(SFN.formatNumber),
    ) { state, args ->
        val n = numberArg(state, SFN.formatNumber, args[0])
        val decimals = args.getOrNull(1)?.let { decimalsOrNull(it) ?: throw mkDecimalsError(state, SFN.formatNumber, it) }
        numberText(n, decimals)
    },
    // A number rounded, as a number (issue #1501): to a whole one by default, which a computed value stored in an
    // integer property needs -- the script's arithmetic keeps a fraction as a fraction. Rounded as `formatNumber` writes.
    ScriptFunction(
        SFN.round, 1, 2, "A number rounded, as a number: to a whole number, or to that many decimals when a count is given.",
        listOf("number", "decimals"), "round(2.567, 2)", "2.57",
        checkArgs = decimalsLiteralCheck(SFN.round),
    ) { state, args ->
        val n = numberArg(state, SFN.round, args[0])
        val decimals = args.getOrNull(1)?.let { decimalsOrNull(it) ?: throw mkDecimalsError(state, SFN.round, it) } ?: 0
        roundedNumber(n, decimals)
    },
    ScriptFunction(
        SFN.currency, 2, 2, "An amount of money, written for its three-letter ISO 4217 currency code.", listOf("number", "code"),
        "currency(1234.5, \"USD\")", $$"$1,234.50",
        checkArgs = ::checkCurrencyLiteral,
    ) { state, args ->
        val n = numberArg(state, SFN.currency, args[0])
        val code = args[1] as? String
        if (code == null || !isCurrencyCode(code)) throw mkCurrencyError(state, args[1])
        currencyText(n, code)
    },
).associateBy { it.name }

private fun numberArg(state: ScriptState, fn: String, v: Any?): Number =
    numOf(v) as? Number ?: throw mkFuncTypeError(state, fn, v, "a number")

/** [v] as a count of decimals `formatNumber` writes, 0 to [maxNumberDecimals]; null when it is not one. */
private fun decimalsOrNull(v: Any?): Int? = (numOf(v) as? Long)?.takeIf { it in 0..maxNumberDecimals.toLong() }?.toInt()

/** Refuses a literal count of decimals that is not one when the template is parsed (issue #1322). */
private fun decimalsLiteralCheck(fn: String): (ScriptState, List<ScriptNode>) -> Unit = check@{ state, args ->
    val decimals = (args.getOrNull(1) as? LiteralNode ?: return@check).value
    if (decimalsOrNull(decimals) == null) throw mkDecimalsError(state, fn, decimals, ScriptError.syntaxError)
}

private fun mkDecimalsError(state: ScriptState, fn: String, v: Any?, code: ScriptError = ScriptError.typeMismatch) = mkScriptException(
    state, code,
    "Template function '$fn' takes a count of decimals from 0 to $maxNumberDecimals but was given ${describeValue(v)}.",
)

/** Refuses a literal currency code that is not shaped like one when the template is parsed (issue #1322). */
private fun checkCurrencyLiteral(state: ScriptState, args: List<ScriptNode>) {
    val code = (args.getOrNull(1) as? LiteralNode ?: return).value
    if (code !is String || !isCurrencyCode(code)) throw mkCurrencyError(state, code, ScriptError.syntaxError)
}

private fun mkCurrencyError(state: ScriptState, v: Any?, code: ScriptError = ScriptError.typeMismatch) = mkScriptException(
    state, code,
    "Template function '${SFN.currency}' takes a three-letter ISO 4217 currency code, such as \"USD\", but was given " +
        "${describeValue(v)}.",
)

/** Refuses a literal `formatDate` style that is not one of [SDSTY.all] when the template is parsed (issue #1321). */
private fun checkDateStyleLiteral(state: ScriptState, args: List<ScriptNode>) {
    val style = (args.getOrNull(1) as? LiteralNode ?: return).value
    if (style !in SDSTY.all) throw mkStyleError(state, style, ScriptError.syntaxError)
}

private fun mkStyleError(state: ScriptState, style: Any?, code: ScriptError = ScriptError.typeMismatch) =
    mkScriptException(
        state, code,
        "Template function '${SFN.formatDate}' takes a style of ${SDSTY.all.joinToString(", ") { "\"$it\"" }} " +
            "but was given ${describeValue(style)}.",
    )

private fun textArg(state: ScriptState, fn: String, v: Any?): String =
    v as? String ?: throw mkFuncTypeError(state, fn, v, "text")

private fun instantArg(state: ScriptState, fn: String, v: Any?): Instant = when (v) {
    is Instant -> v
    // A malformed date is reported as a function type error, so the message names the function the author wrote.
    is String -> v.parseDateOrNull() ?: throw mkFuncTypeError(state, fn, v, "a date")
    else -> throw mkFuncTypeError(state, fn, v, "a date")
}

private fun mkFuncTypeError(state: ScriptState, fn: String, v: Any?, expected: String) = mkScriptException(
    state, ScriptError.typeMismatch,
    "Template function '$fn' expects $expected but was given ${describeValue(v)}.",
)

/** Names a value's kind for an error message, without printing a whole map or list into it. */
@KdrPrivate
fun describeValue(v: Any?): String = when (v) {
    null -> "null"
    is String -> "the text '${v.take(30)}'"
    is Boolean -> "the boolean $v"
    is Map<*, *> -> "an object"
    is Collection<*> -> "a list"
    else -> "the value ${v.fmt()}"
}
