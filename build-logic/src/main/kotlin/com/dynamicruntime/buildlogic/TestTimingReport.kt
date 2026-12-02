package com.dynamicruntime.buildlogic

import java.io.File
import java.util.Locale

/**
 * The report a timed test run writes (issue #2002): every test the run's JVMs timed, ranked by its own time -- its
 * milliseconds less those it spent in deliberate pauses and password hashes, which are slow on purpose.
 *
 * Read from the `jvm-<worker>.tsv` files `TestTiming` (base:common) writes into [dir], one line per test, its fields by
 * position: milliseconds, pause milliseconds, hash milliseconds, the milliseconds its top-level spans account for, the
 * spec, the test, and its spans. Written beside them as `report.md`.
 */
object TestTimingReport {
    private class Row(val fields: List<String>) {
        val ms = fields[0].toDouble()
        val pauseMs = fields[1].toDouble()
        val hashMs = fields[2].toDouble()
        val timedMs = fields[3].toDouble()
        val spec = fields[4]
        val test = fields[5]
        val spans = fields[6]
        val ownMs = ms - pauseMs - hashMs
    }

    /** Writes the report for [dir], titled [title], and returns it; null when no JVM wrote a line. */
    fun write(dir: File, title: String): File? {
        val rows = dir.listFiles { f -> f.name.endsWith(".tsv") }.orEmpty()
            .flatMap { it.readLines() }
            .filter { it.isNotBlank() }
            .map { Row(it.split('\t', limit = 7)) }
            .sortedByDescending { it.ownMs }
        if (rows.isEmpty()) return null
        val out = File(dir, "report.md")
        out.writeText(buildString {
            appendLine("# Test timing: $title")
            appendLine()
            appendLine(
                "${rows.size} tests, ${sec(rows.sumOf { it.ms })} s in all, of which ${sec(rows.sumOf { it.pauseMs })} s " +
                    "pausing on purpose and ${sec(rows.sumOf { it.hashMs })} s hashing passwords. Ranked by each test's own " +
                    "time: its time less those two. Untimed is the time no top-level span accounts for: the test's own code, " +
                    "or work it handed to another thread.",
            )
            appendLine()
            appendLine("| # | Own ms | ms | Pause | Hash | Untimed | Test | Spans |")
            appendLine("| ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |")
            rows.forEachIndexed { i, row ->
                val cells = listOf(
                    "${i + 1}", ms(row.ownMs), ms(row.ms), ms(row.pauseMs), ms(row.hashMs), ms(row.ms - row.timedMs),
                    cell("${row.spec}: ${row.test}"), cell(row.spans.take(spansShown)),
                )
                appendLine(cells.joinToString(" | ", "| ", " |"))
            }
        })
        return out
    }

    /** The spans shown per test: enough for where its time went, short of the whole tree. */
    private const val spansShown = 600

    private fun ms(value: Double) = String.format(Locale.US, "%.1f", value)

    private fun sec(ms: Double) = String.format(Locale.US, "%.1f", ms / 1000)

    private fun cell(text: String) = text.replace("|", "\\|")
}
