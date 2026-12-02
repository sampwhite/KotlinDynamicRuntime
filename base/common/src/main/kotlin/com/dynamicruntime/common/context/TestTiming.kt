package com.dynamicruntime.common.context

import java.io.File

/**
 * Times each unit test, when the build asks with `-Pkdr.testTiming=true` (issue #2002).
 *
 * A test's timer belongs to the test, not to a context: tests share instances (issue #1075), and a test's direct calls
 * run on the instance's context, or on sub contexts made from it, which outlive the test. So the test module's Kotest
 * `ProjectConfig` gives each test a timer of its own on the thread it runs on ([threadTimer]), and every context that
 * has no timer of its own answers that one ([KdrCxt.timer]): a test's direct calls, the requests it sends through the
 * in-process test client, and the instances it boots are all timed in one tree.
 *
 * When the test ends, the config hands the timer to [record], which writes one line for it to `jvm-<worker>.tsv` in
 * the directory the build names ([dirProperty]). The build merges the files into a ranked report.
 *
 * Off -- no directory named, as in every deployment -- [current] is null and nothing is timed or written: what a
 * context pays for it is one null check.
 *
 * **One thread.** Work a test hands to another thread -- a request on a virtual thread, a background job -- is not in
 * its timer, and shows in the report as time the test's spans do not account for.
 */
object TestTiming {
    /** The test JVM's system property naming the directory each JVM writes its tests' lines to. */
    const val dirProperty = "kdr.testTimingDir"

    /** The timer of the test running on this thread. Set by the test module's Kotest config, as a coroutine context element. */
    val threadTimer: ThreadLocal<KdrTimer?> = ThreadLocal()

    private val file: File? = System.getProperty(dirProperty)?.let { dir ->
        val worker = System.getProperty("org.gradle.test.worker") ?: ProcessHandle.current().pid().toString()
        File(dir, "jvm-$worker.tsv").also {
            it.parentFile.mkdirs()
            it.writeText("")
        }
    }

    /** Whether this JVM times its tests. */
    val isOn: Boolean get() = file != null

    /** The timer of the test running on this thread, when tests are being timed. */
    fun current(): KdrTimer? = if (file == null) null else threadTimer.get()

    /** Runs [block] as the span [name] [detail] of the test running on this thread, when there is one: a boot, say. */
    inline fun <T> timed(name: String, detail: String, block: () -> T): T {
        val timer = current() ?: return block()
        timer.open("$name $detail")
        try {
            return block()
        } finally {
            timer.close()
        }
    }

    /**
     * Writes [test] of [spec] as one line, tab-separated: its milliseconds; those in [SPAN.pause] spans and in
     * [SPAN.passwordHash] spans; those its top-level spans account for; the spec; the test; and its spans, three levels
     * down, the largest first under each parent ([ranked]). The build's report reads the fields by position.
     */
    fun record(spec: String, test: String, timer: KdrTimer) {
        val out = file ?: return
        val ms = timer.elapsedMs()
        val pauseMs = KdrTimer.ms(nanosNamed(timer.root, SPAN.pause))
        val hashMs = KdrTimer.ms(nanosNamed(timer.root, SPAN.passwordHash))
        val timedMs = KdrTimer.ms(timer.root.children.values.sumOf { it.nanos })
        val line = listOf(ms, pauseMs, hashMs, timedMs, spec, test, ranked(timer.root, depth = 3)).joinToString("\t") { field(it) }
        // Concurrent specs (`kdr.concurrentSpecs`) end tests on several threads at once.
        synchronized(this) { out.appendText(line + "\n") }
    }

    /** The nanoseconds of the spans under [span] named [name], with or without a detail; one inside another counted once. */
    fun nanosNamed(span: KdrTimer.Span, name: String): Long = span.children.values.sumOf {
        if (it.name == name || it.name.startsWith("$name ")) it.nanos else nanosNamed(it, name)
    }

    /**
     * [span]'s children as [KdrTimer.summary] writes them, [depth] levels down, but the largest first under each parent:
     * a report cuts a long line short, and what it keeps should be where the time went.
     */
    fun ranked(span: KdrTimer.Span, depth: Int, separator: String = "; "): String =
        span.children.values.sortedByDescending { it.nanos }.joinToString(separator) {
            val runs = if (it.count > 1) " ×${it.count}" else ""
            val own = "${it.name} ${KdrTimer.ms(it.nanos)}$runs"
            if (depth <= 1 || it.children.isEmpty()) own else "$own (${ranked(it, depth - 1, ", ")})"
        }

    private fun field(value: Any): String = value.toString().replace('\t', ' ').replace('\n', ' ')
}
