package com.dynamicruntime.buildlogic

import java.io.File
import java.util.Locale

/**
 * The report a timed test run writes (issue #2002): every test the run's JVMs timed, ranked by its own time -- its
 * milliseconds less those it spent in deliberate pauses and password hashes, which are slow on purpose.
 *
 * Read from the `jvm-<worker>.tsv` files `TestTiming` (base:common) writes into [dir], one line per test, its fields by
 * position: milliseconds, pause milliseconds, hash milliseconds, the milliseconds its top-level spans account for, the
 * spec, the test, its flags (`setup` for a spec's setup rather than a test, `first` for the first of either its JVM
 * started), and its spans, every level of them, as `TestTiming.tree` writes them. Written beside them twice:
 * `report.html`, to read, with each test's whole span tree folded under its row, and `report.md`, to search or paste,
 * whose table can hold the spans only as one line, and so shows three levels and cuts a long line short.
 */
object TestTimingReport {
    /** One span, as `TestTiming.tree` writes it, with its children read back under it. */
    private class Span(val count: Int, val nanos: Long, val name: String) {
        val children = mutableListOf<Span>()
        val ms: Double get() = (nanos / 1_000L) / 1_000.0
        val runs: String get() = if (count > 1) " ×$count" else ""
    }

    private class Row(fields: List<String>) {
        val ms = fields[0].toDouble()
        val pauseMs = fields[1].toDouble()
        val hashMs = fields[2].toDouble()
        val timedMs = fields[3].toDouble()
        val spec = fields[4]
        val test = fields[5]
        val flags = fields[6].split(',').filter { it.isNotEmpty() }.toSet()
        val tree = fields.getOrElse(7) { "" }
        val spans = readTree(tree)
        val ownMs = ms - pauseMs - hashMs
        val untimedMs = ms - timedMs
        val isSetup = "setup" in flags
        val isFirst = "first" in flags

        /** What the row is, beyond its name (a setup's is `TestTiming.setupName`): the first its JVM started. */
        val notes: List<String> get() = listOfNotNull(if (isFirst) "first in its JVM" else null)
    }

    /** Ends each span in a line's tree, as `TestTiming.spanEnd` does. */
    private const val spanEnd = '\u001e'

    /** The spans shown per test in the Markdown: enough for where its time went, short of the whole tree. */
    private const val mdSpansShown = 600

    /** Writes the reports for [dir], titled [title], and returns the HTML one; null when no JVM wrote a line. */
    fun write(dir: File, title: String): File? {
        val rows = dir.listFiles { f -> f.name.endsWith(".tsv") }.orEmpty()
            .flatMap { it.readLines() }
            .filter { it.isNotBlank() }
            .map { Row(it.split('\t', limit = 8)) }
            .sortedByDescending { it.ownMs }
        if (rows.isEmpty()) return null
        val heading = "Test timing: $title"
        val (setups, tests) = rows.partition { it.isSetup }
        val summary = "${tests.size} tests, ${sec(tests.sumOf { it.ms })} s, and ${setups.size} spec setups, " +
            "${sec(setups.sumOf { it.ms })} s: ${sec(rows.sumOf { it.ms })} s in all, of which ${sec(rows.sumOf { it.pauseMs })} s " +
            "pausing on purpose and ${sec(rows.sumOf { it.hashMs })} s hashing passwords. Ranked by each one's own time: its " +
            "time less those two. A spec's setup is what its body runs as the spec is built -- an instance booted, a client " +
            "written -- which none of its tests is timed for. The first test and the first setup each JVM started also pay " +
            "for what the JVM does once, loading classes and compiling hot code, so they are slower than their own work. " +
            "Untimed is the time no top-level span accounts for: the code's own work, or work handed to another thread."
        File(dir, "report.md").writeText(markdown(heading, summary, rows))
        return File(dir, "report.html").also { it.writeText(html(heading, summary, rows)) }
    }

    private fun readTree(field: String): List<Span> {
        val top = mutableListOf<Span>()
        val open = ArrayList<Span>()
        for (entry in field.split(spanEnd)) {
            if (entry.isBlank()) continue
            val parts = entry.split(' ', limit = 4)
            val depth = parts[0].toInt()
            val span = Span(parts[1].toInt(), parts[2].toLong(), parts.getOrElse(3) { "" })
            while (open.size > depth) open.removeLast()
            (open.lastOrNull()?.children ?: top).add(span)
            open.add(span)
        }
        return top
    }

    private fun markdown(heading: String, summary: String, rows: List<Row>) = buildString {
        appendLine("# $heading")
        appendLine()
        appendLine(
            "$summary The spans are shown three levels down, and cut short past $mdSpansShown characters (…); " +
                "`report.html` has them all.",
        )
        appendLine()
        appendLine("| # | Own ms | ms | Pause | Hash | Untimed | Test | Spans |")
        appendLine("| ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |")
        rows.forEachIndexed { i, row ->
            val spans = row.spans.joinToString("; ") { line(it, 3) }
            val shown = if (spans.length > mdSpansShown) spans.take(mdSpansShown - 1) + "…" else spans
            val cells = listOf(
                "${i + 1}", ms(row.ownMs), ms(row.ms), ms(row.pauseMs), ms(row.hashMs), ms(row.untimedMs),
                mdCell("${row.spec}: ${row.test}" + row.notes.joinToString("") { " ($it)" }), mdCell(shown),
            )
            appendLine(cells.joinToString(" | ", "| ", " |"))
        }
    }

    /** A span on one line, as the request log writes one: its children in parentheses, [depth] levels down. */
    private fun line(span: Span, depth: Int): String {
        val own = "${span.name} ${span.ms}${span.runs}"
        if (depth <= 1 || span.children.isEmpty()) return own
        return "$own (${span.children.joinToString(", ") { line(it, depth - 1) }})"
    }

    /**
     * The HTML report. A row's tree is drawn when the row is first opened, from the row's line in `trees`: drawn for
     * every row up front, the page is three times the size and slow to open.
     */
    private fun html(heading: String, summary: String, rows: List<Row>) = buildString {
        append(
            """
            <!doctype html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>${esc(heading)}</title>
            <style>
            %css%
            </style>
            </head>
            <body>
            <h1>${esc(heading)}</h1>
            <p>${esc(summary)} Open a test's spans to see all of them, the largest first under each parent. Click a column's
            heading to sort by it.</p>
            <p><input id="filter" type="search" placeholder="Show only the tests whose name has…" autocomplete="off"></p>
            <table>
            <thead><tr><th class="num">#</th><th class="num">Own ms</th><th class="num">ms</th><th class="num">Pause</th>
            <th class="num">Hash</th><th class="num">Untimed</th><th>Test</th><th>Spans</th></tr></thead>
            <tbody>

            """.trimIndent().replace("%css%", css),
        )
        rows.forEachIndexed { i, row ->
            append("<tr><td class=\"num\">${i + 1}</td>")
            for (value in listOf(row.ownMs, row.ms, row.pauseMs, row.hashMs, row.untimedMs)) {
                append("<td class=\"num\">${ms(value)}</td>")
            }
            val notes = row.notes.joinToString("") { " <span class=\"note\">${esc(it)}</span>" }
            append("<td class=\"test\"><span class=\"spec\">${esc(row.spec)}</span> ${esc(row.test)}$notes</td><td class=\"spans\">")
            if (row.spans.isNotEmpty()) {
                val top = row.spans.joinToString("; ") { "${it.name} ${it.ms}${it.runs}" }
                append("<details data-tree=\"$i\"><summary>${esc(top)}</summary></details>")
            }
            append("</td></tr>\n")
        }
        append("</tbody>\n</table>\n<script>\nconst trees = [\n")
        for (row in rows) append(jsString(row.tree)).append(",\n")
        append("];\n$script\n</script>\n</body>\n</html>\n")
    }

    private val css = """
        :root { color-scheme: light dark; --bg: #FFFFFF; --text: #0F172A; --dim: #475569; --line: #E2E8F0; --head: #F1F5F9;
          --accent: #4F46E5; }
        @media (prefers-color-scheme: dark) {
          :root { --bg: #0F172A; --text: #E2E8F0; --dim: #94A3B8; --line: #334155; --head: #1E293B; --accent: #818CF8; }
        }
        body { margin: 16px; background: var(--bg); color: var(--text);
          font: 14px/1.4 system-ui, -apple-system, Segoe UI, Helvetica, Arial, sans-serif; }
        h1 { font-size: 20px; margin: 0 0 8px; }
        p { color: var(--dim); max-width: 960px; }
        #filter { width: min(480px, 100%); padding: 6px 8px; font: inherit; }
        table { border-collapse: collapse; width: 100%; }
        th, td { border-bottom: 1px solid var(--line); padding: 4px 8px; vertical-align: top; text-align: left; }
        th { position: sticky; top: 0; background: var(--head); cursor: pointer; white-space: nowrap; }
        .num { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }
        .test { min-width: 200px; max-width: 360px; }
        .spec { color: var(--accent); font-weight: 600; }
        .spans { min-width: 420px; }
        .spans > details > summary { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 60vw;
          color: var(--dim); }
        ul { list-style: none; margin: 0; padding-left: 18px; }
        .spans > details > ul { padding-left: 0; }
        summary { cursor: pointer; }
        .ms { display: inline-block; min-width: 72px; text-align: right; margin-right: 8px; font-variant-numeric: tabular-nums; }
        .runs { color: var(--dim); }
        .note { font-size: 12px; color: var(--dim); border: 1px solid var(--line); border-radius: 4px; padding: 0 4px;
          white-space: nowrap; }
    """.trimIndent()

    private val script = """
        // One test's tree as TestTiming writes it: each span its depth, count, nanoseconds, and name, ended by U+001E.
        // A span with children folds them, open for the first two levels.
        function draw(field) {
          const top = document.createElement('ul');
          const lists = [top];
          for (const entry of field.split('\u001e')) {
            if (!entry) continue;
            const [depth, count, nanos, ...name] = entry.split(' ');
            const d = Number(depth);
            const label = document.createElement('span');
            const ms = document.createElement('span');
            ms.className = 'ms';
            ms.textContent = (Math.floor(Number(nanos) / 1000) / 1000).toFixed(3);
            label.append(ms, name.join(' '));
            if (Number(count) > 1) {
              const runs = document.createElement('span');
              runs.className = 'runs';
              runs.textContent = ' ×' + count;
              label.append(runs);
            }
            const li = document.createElement('li');
            li.append(label);
            lists[d].append(li);
            const kids = document.createElement('ul');
            const fold = document.createElement('details');
            fold.open = d < 2;
            const head = document.createElement('summary');
            head.append(label);
            fold.append(head, kids);
            li.replaceChildren(fold);
            lists.length = d + 1;
            lists[d + 1] = kids;
          }
          // A span with no children is a plain line, not a fold with nothing in it.
          for (const fold of top.querySelectorAll('details')) {
            const kids = fold.lastChild;
            if (kids.children.length === 0) fold.replaceWith(fold.firstChild.firstChild);
          }
          return top;
        }
        const body = document.querySelector('tbody');
        body.addEventListener('toggle', (e) => {
          const row = e.target;
          if (row.dataset.tree === undefined || !row.open || row.dataset.drawn) return;
          row.dataset.drawn = 'yes';
          row.append(draw(trees[Number(row.dataset.tree)]));
        }, true);
        document.getElementById('filter').addEventListener('input', (e) => {
          const q = e.target.value.toLowerCase();
          for (const tr of body.rows) tr.hidden = q !== '' && !tr.cells[6].textContent.toLowerCase().includes(q);
        });
        document.querySelectorAll('th').forEach((th, col) => {
          if (col === 7) return;
          let down = col !== 0 && col !== 6;
          th.addEventListener('click', () => {
            const key = (tr) => col === 6 ? tr.cells[6].textContent : parseFloat(tr.cells[col].textContent);
            const sorted = [...body.rows].sort((a, b) => {
              const x = key(a), y = key(b);
              const c = typeof x === 'string' ? x.localeCompare(y) : x - y;
              return down ? -c : c;
            });
            body.append(...sorted);
            down = !down;
          });
        });
    """.trimIndent()

    private fun ms(value: Double) = String.format(Locale.US, "%.1f", value)

    private fun sec(ms: Double) = String.format(Locale.US, "%.1f", ms / 1000)

    private fun mdCell(text: String) = text.replace("|", "\\|")

    private fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** [text] as a JavaScript string literal, safe inside a `<script>`: no `</script>` can end it early. */
    private fun jsString(text: String) = buildString {
        append('"')
        for (c in text) {
            when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' || c == '<' || c == ' ' || c == ' ' -> append(String.format(Locale.US, "\\u%04x", c.code))
                else -> append(c)
            }
        }
        append('"')
    }
}
