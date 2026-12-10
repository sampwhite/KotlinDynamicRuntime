package com.dynamicruntime.common.util

import com.dynamicruntime.common.exception.KdrException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A bare script expression evaluated to a value (issue #1501), where a template renders text: the grammar a template's
 * `${...}` block takes, the paths it reads for a definition check, and whether it pulls fragment copy. In `commonTest`,
 * so the backend and the browser compute alike.
 */
class ScriptExpressionTest {
    @Test
    fun evaluatesToTypedValues() {
        assertEquals(50.0, ScriptExpression.parse("perItem * count").evaluate(mapOf("perItem" to 12.5, "count" to 4L)))
        assertEquals(true, ScriptExpression.parse("a > 2 && b").evaluate(mapOf("a" to 3L, "b" to true)))
        assertEquals("ab", ScriptExpression.parse("x ~ y").evaluate(mapOf("x" to "a", "y" to "b")))
        assertNull(ScriptExpression.parse("x ?: null").evaluate(emptyMap()))
    }

    @Test
    fun containsTellsWhetherTextHoldsAPart() {
        // How a template tells an email from a name (issue #1430), so its author decides what a reader sees.
        val pick = ScriptExpression.parse("""contains(name, "@") ? "a reviewer" : name""")
        assertEquals("a reviewer", pick.evaluate(mapOf("name" to "ada@walk.test")))
        assertEquals("Ada Lovelace", pick.evaluate(mapOf("name" to "Ada Lovelace")))
        assertEquals("Approved by Ada.", $$"""Approved by ${contains(name, "@") ? "a reviewer" : name}.""".evalTemplate(mapOf("name" to "Ada")))
        // Text only, as written: a number is a type mismatch, and the test is case-sensitive.
        assertFailsWith<KdrException> { ScriptExpression.parse("contains(n, \"4\")").evaluate(mapOf("n" to 42L)) }
        assertFalse(ScriptExpression.parse("contains(name, \"ADA\")").evaluate(mapOf("name" to "ada")) as Boolean)
        // Its arity is checked while parsing, with no data at hand.
        assertFailsWith<KdrException> { ScriptExpression.parse("contains(name)") }
    }

    @Test
    fun aBareMissingValueThrowsWithItsCode() {
        val e = assertFailsWith<KdrException> { ScriptExpression.parse("a * b").evaluate(mapOf("a" to 2L)) }
        assertEquals(ScriptError.missingKey, e.extraData[KdrException.errorCodeKey])
    }

    /** With `absentIsNull` (issue #2053) a value not there is null, and so is what an operator makes of it; a real fault still throws. */
    @Test
    fun aMissingValueCanReadAsNull() {
        fun value(text: String, vararg data: Pair<String, Any?>) = ScriptExpression.parse(text).evaluate(mapOf(*data), absentIsNull = true)
        for (text in listOf("a", "a.b", "a + 1", "-a", "a ~ \"x\"", "a > 2", "2 > a * 3", "upper(a)")) assertNull(value(text), text)
        assertEquals(true, value("a || b", "b" to true))
        assertEquals(true, value("!(a > 2)"))
        assertEquals(false, value("a == 1"))
        assertEquals(true, value("a != 1"))
        assertFailsWith<KdrException> { value("a > 2", "a" to "lots") }
        assertFailsWith<KdrException> { value("a == 1", "a" to "1") }
    }

    /** Whether an expression could come out `true` (issue #2053): a test could, and text or a number could not. */
    @Test
    fun tellsWhetherItCouldBeTrue() {
        fun could(text: String) = ScriptExpression.parse(text).canBeTrue { it == "flag" }
        val tests = listOf(
            "flag", "!name", "name == \"x\"", "n > 2", "n || name", "contains(name, \"x\")", "flag ?: n", "n ? n : flag", "true",
        )
        for (text in tests) assertTrue(could(text), text)
        for (text in listOf("name", "n + 1", "-n", "name ~ \"x\"", "upper(name)", "n ?: name", "flag ? n : name", "false", "\"true\"")) {
            assertFalse(could(text), text)
        }
        // A function whose example answers yes or no says that it does.
        for (fn in scriptFunctions.values) assertEquals(fn.exampleResult in setOf("true", "false"), fn.answersYesNo, fn.name)
    }

    @Test
    fun parseFaultsAreRefused() {
        assertEquals(
            ScriptError.emptyExpression,
            assertFailsWith<KdrException> { ScriptExpression.parse("  ") }.extraData[KdrException.errorCodeKey],
        )
        assertEquals(
            ScriptError.syntaxError,
            assertFailsWith<KdrException> { ScriptExpression.parse("a *") }.extraData[KdrException.errorCodeKey],
        )
    }

    @Test
    fun reportsThePathsItReadsAndWhetherItPullsCopy() {
        val e = ScriptExpression.parse("a.b * (c ?: 1)")
        assertEquals(setOf("a.b"), e.paths.required)
        assertEquals(setOf("c"), e.paths.optional)
        assertFalse(e.pullsFragments)
        assertTrue(ScriptExpression.parse("""@t("x.y")""").pullsFragments)
    }
}
