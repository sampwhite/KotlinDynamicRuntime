package com.dynamicruntime.common.util

import com.dynamicruntime.common.exception.KdrException

/**
 * One script expression, written bare -- `perItemAmount * itemCount`, the inside of a `${...}` block without the
 * braces -- parsed once and evaluated to a **value** (issue #1501), where [evalTemplate] always renders text. The
 * grammar is the template's own (literals, arithmetic, `~`, comparison, `&& || !`, `?:`, the ternary, and the
 * built-in functions), so an expression a template accepts here means the same thing.
 *
 * Built for a value computed from data and stored, such as a schema function's: the paths it reads ([paths]) let a
 * definition be checked against the type it reads before anything is evaluated, and [pullsFragments] lets a caller
 * refuse `@t`, which has no copy to pull from when an expression is evaluated over data.
 *
 * Strict, as a template is: a bare path that is absent or null throws ([evaluate]); `?:` says what to use instead. A test
 * over a form that may be half filled in asks for the other reading, where a value that is not there is null.
 */
class ScriptExpression private constructor(
    /** The expression as written. */
    val text: String,
    private val node: ScriptNode,
) {
    /** The data paths the expression reads: required where read bare, optional where read under `?:` or a test. */
    val paths: TemplatePaths by lazy {
        val required = LinkedHashSet<String>()
        val optional = LinkedHashSet<String>()
        collectPaths(node, tolerant = false, required = required, optional = optional, depth = 0)
        TemplatePaths(required, optional - required)
    }

    /** Whether the expression pulls fragment copy with `@t`, literal key or computed. */
    val pullsFragments: Boolean by lazy { anyNode(node, 0) { it is FragmentNode } }

    /**
     * Whether the expression calls a function that reads the zone or the clock (issue #2126, [ScriptFunction.readsEnv]), so
     * that its value depends on where and when it is worked out and not only on the data.
     */
    val readsEnv: Boolean by lazy { anyNode(node, 0) { it is CallNode && it.fn.readsEnv } }

    /**
     * The value of the expression over [data] -- a number, text, a boolean, a list, a map, or null -- or a thrown
     * [KdrException] carrying its `ScriptError` code, as a template's failure does. [env] is what the date functions
     * read (the zone and now); none reads the deployment's.
     *
     * With [absentIsNull] (issue #2053) a path that is absent or null is null rather than a fault, and so is what an
     * operator or a function makes of one, except that `==` and `!=` compare it and a condition takes it as false. So
     * `waived || finished` is decided by whichever is there, and `amount > 5` with no amount is not a yes.
     */
    fun evaluate(data: Map<String, Any?>, env: ScriptEnv? = null, absentIsNull: Boolean = false): Any? =
        evalNode(ScriptState(text, '$', env = env, absentIsNull = absentIsNull), data, node, tolerant = absentIsNull, depth = 0)

    /**
     * Whether the expression could come out `true` itself (issue #2053), for a rule that asks for exactly that: a test, or a
     * path [isYesNo] says holds a yes or no. Text, a number, and arithmetic could not, whatever the data. Judged by the kind
     * of each part and not by its value, so `a && false` passes.
     */
    fun canBeTrue(isYesNo: (String) -> Boolean): Boolean = canBeTrue(node, isYesNo, 0)

    private fun canBeTrue(n: ScriptNode, isYesNo: (String) -> Boolean, depth: Int): Boolean {
        // Deeper than an evaluation goes, which reports it.
        if (depth >= SEXP.maxDepth) return true
        val next = depth + 1
        return when (n) {
            is LiteralNode -> n.value == true
            is PathNode -> isYesNo(n.text)
            is CallNode -> n.fn.answersYesNo
            is UnaryNode -> n.op == "!"
            is BinaryNode -> n.op !in valueOps
            is ElvisNode -> canBeTrue(n.left, isYesNo, next) || canBeTrue(n.right, isYesNo, next)
            is TernaryNode -> canBeTrue(n.whenTrue, isYesNo, next) || canBeTrue(n.whenFalse, isYesNo, next)
            // Copy is text.
            is FragmentNode -> false
        }
    }

    /** Whether [test] is true of [n] or of a part of it. */
    private fun anyNode(n: ScriptNode, depth: Int, test: (ScriptNode) -> Boolean): Boolean {
        if (depth >= SEXP.maxDepth) return false
        if (test(n)) return true
        val parts = when (n) {
            is LiteralNode, is PathNode, is FragmentNode -> emptyList()
            is CallNode -> n.args
            is UnaryNode -> listOf(n.operand)
            is BinaryNode -> listOf(n.left, n.right)
            is ElvisNode -> listOf(n.left, n.right)
            is TernaryNode -> listOf(n.cond, n.whenTrue, n.whenFalse)
        }
        return parts.any { anyNode(it, depth + 1, test) }
    }

    companion object {
        /** The operators that make a number or text; every other one answers yes or no. */
        private val valueOps = setOf("+", "-", "*", "/", "%", "~")

        /**
         * [text] parsed as one expression, or a thrown [KdrException] carrying the `ScriptError` code and where in
         * [text] the fault is: an empty expression, a syntax error, or trailing input.
         */
        fun parse(text: String): ScriptExpression {
            val state = ScriptState(text, '$')
            if (text.isBlank()) {
                throw mkScriptException(state, ScriptError.emptyExpression, "The script expression is empty.")
            }
            return ScriptExpression(text, ScriptParser(state, tokenize(state, text)).parseAll())
        }
    }
}
