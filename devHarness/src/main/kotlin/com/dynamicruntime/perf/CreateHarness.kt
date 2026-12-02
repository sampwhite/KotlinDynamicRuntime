package com.dynamicruntime.perf

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrTimer
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.kdn.Startup
import java.io.File
import java.lang.management.ManagementFactory
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The create harness (issue #1990): times creating a form of five simple traits on an in-process node over in-memory H2,
 * and writes a report of where the time goes. `./gradlew :devHarness:perfCreate`; it takes a minute or two. Its parts,
 * each a section of the report:
 *
 * - **growth**: the counted, unique create through the workflow as the node's forms grow to thousands, timed at each
 *   size. First, so the node holds only the forms it counts: every form the harness creates stays cached, and the
 *   cache's size is a cost of every write (each table says how many it held).
 * - **serial**: every [CreateVariant] by every [CreatePath], warmed, then timed one after another -- the latency of one
 *   create, and its spans averaged over the runs.
 * - **concurrent**: the counted, unique variant through the workflow, on 1 to 16 threads at once, first all in one client
 *   (one counter, its row locked by every create) and then a client per thread -- throughput, latency, and the waits.
 *
 * The node is a test node with the response check off (`validateResponseSchema`), which no deployment runs. Its pool
 * is in-memory H2's, four connections; a Postgres node's is twenty.
 */
fun main(args: Array<String>) {
    val options = HarnessOptions.parse(args)
    val report = CreateHarness(options).run()
    val dir = File(System.getProperty("kdr.perf.outDir") ?: "build/perfCreate").also { it.mkdirs() }
    val file = File(dir, "create-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.md")
    file.writeText(report)
    println(report)
    println("Report written to ${file.absolutePath}")
    // The node's background services hold the JVM open.
    exitProcess(0)
}

/** What a run measures: its sizes, and which parts. */
class HarnessOptions(
    val warmup: Int,
    val runs: Int,
    val threads: List<Int>,
    val perThread: Int,
    val growth: List<Int>,
    val parts: Set<String>,
) {
    companion object {
        const val serial = "serial"
        const val concurrent = "concurrent"
        const val growth = "growth"

        /** `--name value` pairs; each has a default, so none is required. */
        fun parse(args: Array<String>): HarnessOptions {
            val given = args.toList().chunked(2).filter { it.size == 2 && it[0].startsWith("--") }
                .associate { it[0].removePrefix("--") to it[1] }

            fun ints(name: String, default: String) = (given[name] ?: default).split(',').map { it.trim().toInt() }
            return HarnessOptions(
                warmup = ints("warmup", "300").single(),
                runs = ints("runs", "500").single(),
                threads = ints("threads", "1,2,4,8,16"),
                perThread = ints("perThread", "150").single(),
                growth = ints("growth", "1000,5000"),
                parts = (given["parts"] ?: "$serial,$concurrent,$growth").split(',').map { it.trim() }.toSet(),
            )
        }
    }
}

/** The times of a set of creates, in milliseconds, and their spans summed. */
class Sample {
    val latencies = ArrayList<Double>()
    val spans = KdrTimer.Span("")
    var failures = 0
    var firstFailure: String? = null

    /** Milliseconds the JVM spent collecting garbage while the sample ran, in all. */
    var gcMs = 0L

    /** The slowest create's milliseconds, and its spans on one line: what an outlier was doing. */
    var slowestMs = 0.0
    var slowest: String? = null

    fun add(other: Sample) {
        latencies.addAll(other.latencies)
        spans.merge(other.spans)
        failures += other.failures
        gcMs = maxOf(gcMs, other.gcMs)
        if (other.slowestMs > slowestMs) {
            slowestMs = other.slowestMs
            slowest = other.slowest
        }
        if (firstFailure == null) firstFailure = other.firstFailure
    }

    fun percentile(p: Double): Double {
        if (latencies.isEmpty()) return 0.0
        val sorted = latencies.sorted()
        return sorted[((p / 100.0) * (sorted.size - 1)).toInt()]
    }

    val mean: Double get() = if (latencies.isEmpty()) 0.0 else latencies.average()
}

class CreateHarness(private val options: HarnessOptions) {
    private val cxt: KdrCxt = Startup.mkTestBootCxt(
        "perfCreate", "perfCreate", mapOf(ACFG.validateResponseSchema to false),
    )
    private val out = StringBuilder()
    private val clientCount = AtomicInteger()

    /** A fresh client of [variant]: its own counter, and no forms yet. */
    private fun scenario(variant: CreateVariant) = CreateScenario(cxt, "perf${clientCount.incrementAndGet()}${variant.name}", variant)

    private fun owner(scenario: CreateScenario, n: Int): TestUser = scenario.owner("owner$n@${scenario.client}.test")

    /** Creates forms [from] until [count] of them as [user], timing each, and keeping the first failure rather than stopping. */
    private fun creates(scenario: CreateScenario, user: TestUser, from: Int, count: Int, path: CreatePath): Sample {
        val sample = Sample()
        val gcBefore = gcMs()
        for (i in from until from + count) {
            val started = System.nanoTime()
            try {
                val handler = scenario.create(user, i, path)
                val ms = (System.nanoTime() - started) / 1_000_000.0
                sample.latencies.add(ms)
                handler.timer?.let { timer ->
                    sample.spans.merge(timer.root)
                    if (ms > sample.slowestMs) {
                        sample.slowestMs = ms
                        sample.slowest = timer.summary(6)
                    }
                }
            } catch (e: Exception) {
                sample.failures++
                if (sample.firstFailure == null) sample.firstFailure = e.message?.take(300)
            }
        }
        sample.gcMs = gcMs() - gcBefore
        return sample
    }

    /** The forms the node's form cache holds: what every write's cache refresh is sized by. */
    private fun cachedForms(): Int = GedraDataService.get(cxt).dataCache?.snapshot?.byId?.size ?: 0

    private fun gcMs(): Long = ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionTime.coerceAtLeast(0) }

    fun run(): String {
        out.appendLine("# Creating a form: where the time goes (issue #1990)")
        out.appendLine()
        out.appendLine(
            "In-process test node, in-memory H2 (a pool of 4), response check off. Five traits, nine fields. " +
                "Warmup ${options.warmup}, runs ${options.runs}; the JVM has ${Runtime.getRuntime().availableProcessors()} processors.",
        )
        // A first warmup of the whole path, so the first variant measured is not also paying for class loading and JIT.
        scenario(CreateVariant.both).let { s -> creates(s, owner(s, 0), 1, options.warmup, CreatePath.workflow) }
        if (HarnessOptions.growth in options.parts) growth()
        if (HarnessOptions.serial in options.parts) serial()
        if (HarnessOptions.concurrent in options.parts) concurrent()
        return out.toString()
    }

    private fun serial() {
        out.appendLine()
        out.appendLine("## Serial: one create at a time")
        out.appendLine()
        out.appendLine("| variant | path | forms cached | mean ms | p50 | p95 | p99 | GC ms | failures |")
        out.appendLine("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        val breakdowns = ArrayList<Pair<String, Sample>>()
        for (variant in CreateVariant.entries) {
            for (path in CreatePath.entries) {
                val s = scenario(variant)
                val user = owner(s, 1)
                creates(s, user, 1, options.warmup, path)
                val sample = creates(s, user, options.warmup + 1, options.runs, path)
                out.appendLine(
                    "| ${variant.name} | ${path.name} | ${cachedForms()} | ${f(sample.mean)} | ${f(sample.percentile(50.0))} | " +
                        "${f(sample.percentile(95.0))} | ${f(sample.percentile(99.0))} | ${sample.gcMs} | ${sample.failures} |",
                )
                if (path == CreatePath.workflow) breakdowns.add("${variant.name} by workflow" to sample)
            }
        }
        for ((label, sample) in breakdowns) {
            out.appendLine()
            out.appendLine("### Spans: $label, per create")
            spanTable(sample)
        }
    }

    private fun concurrent() {
        out.appendLine()
        out.appendLine("## Concurrent: unique name and counter, by workflow")
        out.appendLine()
        out.appendLine(
            "Each thread creates ${options.perThread} forms as its own owner, after a warmup of its own. " +
                "**One client** shares one counter; **a client each** gives every thread its own.",
        )
        out.appendLine()
        out.appendLine(
            "| clients | threads | forms cached | creates/s | mean ms | p50 | p95 | p99 | connection wait ms/create | " +
                "lock ms/create | GC ms | failures |",
        )
        out.appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        val worst = ArrayList<Pair<String, Sample>>()
        for (shared in listOf(true, false)) {
            for (t in options.threads) {
                val one = if (shared) scenario(CreateVariant.both) else null
                val workers = (1..t).map { n ->
                    val s = one ?: scenario(CreateVariant.both)
                    s to owner(s, n)
                }
                // Each worker warms its own path first, apart from the timed part.
                workers.forEach { (s, u) -> creates(s, u, 1, 20, CreatePath.workflow) }
                val samples = Array(t) { Sample() }
                val start = CountDownLatch(1)
                val threads = workers.mapIndexed { n, (s, u) ->
                    thread(name = "perf-$n") {
                        start.await()
                        samples[n] = creates(s, u, 21, options.perThread, CreatePath.workflow)
                    }
                }
                val began = System.nanoTime()
                start.countDown()
                threads.forEach { it.join() }
                val seconds = (System.nanoTime() - began) / 1e9
                val all = Sample().also { sum -> samples.forEach { sum.add(it) } }
                val label = if (shared) "one" else "each"
                val n = all.latencies.size.coerceAtLeast(1)
                out.appendLine(
                    "| $label | $t | ${cachedForms()} | ${f(all.latencies.size / seconds, 0)} | ${f(all.mean)} | " +
                        "${f(all.percentile(50.0))} | ${f(all.percentile(95.0))} | ${f(all.percentile(99.0))} | " +
                        "${f(sumNamed(all.spans, "db.connectionWait") / n)} | ${f(sumNamed(all.spans, "tran.lock") / n)} | " +
                        "${all.gcMs} | ${all.failures} |",
                )
                all.firstFailure?.let { out.appendLine("|  | first failure: ${it.replace('|', '/').replace('\n', ' ')} |||||||||||") }
                if (t == options.threads.max()) worst.add("$label client, $t threads" to all)
            }
        }
        for ((label, sample) in worst) {
            out.appendLine()
            out.appendLine("### Spans: $label, per create")
            spanTable(sample)
        }
    }

    private fun growth() {
        out.appendLine()
        out.appendLine("## Growth: the node's forms, unique name and counter, by workflow")
        out.appendLine()
        out.appendLine(
            "All one owner's, so the owner's forms grow with the node's. **Cache refresh** is every `db.tranOpening`: the " +
                "form cache catching up with the writes before a transaction opens.",
        )
        out.appendLine()
        out.appendLine("| forms cached | mean ms | p50 | p95 | p99 | handler ms | after send ms | cache refresh ms | GC ms |")
        out.appendLine("| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        val s = scenario(CreateVariant.both)
        val user = owner(s, 1)
        var next = 1
        val timedRuns = 200
        var largest: Sample? = null
        // The first row is the node as the warmup left it; each later one fills it to the size asked first, untimed.
        for (size in listOf(0) + options.growth) {
            val filling = size - cachedForms()
            if (filling > 0) {
                user.client.timing = false
                creates(s, user, next, filling, CreatePath.workflow)
                user.client.timing = true
                next += filling
            }
            val cached = cachedForms()
            val sample = creates(s, user, next, timedRuns, CreatePath.workflow)
            next += timedRuns
            largest = sample
            val n = sample.latencies.size.coerceAtLeast(1)
            val handler = sample.spans.children["handler"]?.nanos ?: 0
            out.appendLine(
                "| $cached | ${f(sample.mean)} | ${f(sample.percentile(50.0))} | ${f(sample.percentile(95.0))} | " +
                    "${f(sample.percentile(99.0))} | ${f(KdrTimer.ms(handler) / n)} | ${f(afterSendMs(sample.spans) / n)} | " +
                    "${f(sumNamed(sample.spans, "db.tranOpening") / n)} | ${sample.gcMs} |",
            )
        }
        largest?.let {
            out.appendLine()
            out.appendLine("### Spans: at the largest size, per create")
            spanTable(it)
        }
    }

    /** The spans after the response was sent: the request's bookkeeping, which its caller waits for in-process. */
    private fun afterSendMs(root: KdrTimer.Span): Double {
        val names = root.children.keys.toList()
        val after = names.indexOf("send").takeIf { it >= 0 } ?: return 0.0
        return names.drop(after + 1).sumOf { KdrTimer.ms(root.children.getValue(it).nanos) }
    }

    /** The milliseconds of every span named [name], wherever it sits. */
    private fun sumNamed(span: KdrTimer.Span, name: String): Double =
        span.children.values.sumOf { (if (it.name == name) KdrTimer.ms(it.nanos) else 0.0) + sumNamed(it, name) }

    /** [sample]'s spans as rows, four levels down, each averaged over its creates. */
    private fun spanTable(sample: Sample) {
        val n = sample.latencies.size.coerceAtLeast(1)
        out.appendLine()
        out.appendLine("| span | ms | runs | self ms |")
        out.appendLine("| --- | ---: | ---: | ---: |")
        fun rows(span: KdrTimer.Span, depth: Int) {
            for (child in span.children.values) {
                val ms = KdrTimer.ms(child.nanos) / n
                if (ms < 0.005 && depth > 0) continue
                val runs = child.count.toDouble() / n
                val self = if (child.children.isEmpty()) "" else f(KdrTimer.ms(child.selfNanos) / n)
                out.appendLine("| ${"&nbsp;&nbsp;".repeat(depth * 2)}${child.name} | ${f(ms)} | ${f(runs, 1)} | $self |")
                if (depth < 3) rows(child, depth + 1)
            }
        }
        rows(sample.spans, 0)
        sample.slowest?.let {
            out.appendLine()
            out.appendLine("The slowest, ${f(sample.slowestMs)} ms: `$it`")
        }
    }

    private fun f(value: Double, places: Int = 3): String = "%.${places}f".format(value)
}
