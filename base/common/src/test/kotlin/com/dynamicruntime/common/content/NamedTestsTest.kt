package com.dynamicruntime.common.content

import com.dynamicruntime.common.exception.KdrException
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import java.io.File

/**
 * Every test a document names exists, and opens with its story (issue #2141). `docs/design/gedra/value-timing.md` says what
 * the platform does in a number of cases, and names the tests that hold each, so that a reader can go from the one to the
 * other. A document names a test by its file and its name rather than by a link to a line, which would go stale without a
 * word; this is what makes a renamed test fail the build.
 *
 * A test is named by an item of a list, nested or not, of this form, which may go on over more lines indented beneath it:
 *
 * ```markdown
 * - `StampWhenFlowTest`: "the stamp is cleared on unrelease"
 * ```
 *
 * The name is a Kotest string spec's, or a function's in a test written as a class. Directly above the test there has to be
 * a comment, which tells the case in plain English: who does what, what they see, and why it should be so.
 *
 * It runs with [RepoDocLinksTest], over the same documents: `./gradlew :base:common:docLinksTest`.
 *
 * Theme: #DOCDR.
 */
class NamedTestsTest : StringSpec({
    fun filesIn(property: String): List<File> {
        val paths = System.getProperty(property) ?: throw KdrException(
            "No '$property' system property: run this through Gradle, as `./gradlew :base:common:docLinksTest`.",
        )
        return paths.split(File.pathSeparator).filter { it.isNotEmpty() }.map { File(it) }.filter { it.exists() }
    }

    "every test a document names exists, and opens with its story" {
        val sources = filesIn("kdr.testSources").associateBy { it.name.removeSuffix(".kt") }
        val named = filesIn(RDL.repoDocsProperty).flatMap { doc -> namedTests(doc.readText()).map { doc.name to it } }
        named.size shouldBeGreaterThan 40
        named.mapNotNull { (doc, test) ->
            val source = sources[test.first] ?: return@mapNotNull "$doc names '${test.first}', which is no test file."
            problemWith(source.readText(), test.second)?.let { "$doc names \"${test.second}\" of '${test.first}', $it" }
        }.shouldBeEmpty()
    }

    "a name that goes on over a second line is read whole, and other list items are not tests" {
        val text = "- `ATest`: \"one name\"\n- `BTest`: \"a longer\n  name\"\n- `C`: \"not a test\"\n- `DTest` is prose.\n" +
            "  - `ETest`: \"a nested\n    one\"\n"
        namedTests(text) shouldContainExactly listOf("ATest" to "one name", "BTest" to "a longer name", "ETest" to "a nested one")
    }

    "a test is found by its name, and has to have a comment above it" {
        val spec = "    // Who does what.\n    \"told\" {\n    }\n\n    \"untold\" {\n    }\n"
        val functions = "    // Who does what.\n    @Test\n    fun told() {\n    }\n\n    @Test\n    fun untold() {\n    }\n"
        for (source in listOf(spec, functions)) {
            listOf("told", "untold", "gone").map { problemWith(source, it) } shouldContainExactly
                listOf(null, "which has no comment above it telling its story.", "which it does not have.")
        }
    }
})

private val namedTestRegex = Regex("""^ *- `(\w+Test)`: "(.+?)"$""", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL))

/** The tests [markdown] names, each its file's name and its own, with a name broken over lines put back together. */
private fun namedTests(markdown: String): List<Pair<String, String>> =
    namedTestRegex.findAll(markdown).map { it.groupValues[1] to it.groupValues[2].replace(Regex("""\s+"""), " ") }.toList()

/** What is wrong with the test called [name] in [source], the text of its file, or null for nothing. */
private fun problemWith(source: String, name: String): String? {
    val lines = source.lines().map { it.trim() }
    val at = lines.indexOfFirst { it == "\"$name\" {" || it.startsWith("fun $name(") }
    if (at < 0) return "which it does not have."
    val above = lines.take(at).last { !it.startsWith("@") }
    return if (above.startsWith("//") || above.endsWith("*/")) null else "which has no comment above it telling its story."
}
