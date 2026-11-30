package com.dynamicruntime.common.startup

import com.dynamicruntime.common.context.KdrCxt
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.concurrent.thread

/**
 * The shutdown's judgment and its passes (issue #1921), without stopping anything: the judgment is a function of what
 * was in progress and when the last request came, and a pass is a loop over services, so neither needs a JVM to exit.
 */
class NodeShutdownTest : StringSpec({
    "nothing in progress and no request for five seconds is quiet; a request just before the stop is not" {
        ShutdownJudgment.of(emptyList(), null, waitMs = 0).outcome shouldBe ShutdownOutcome.quiet
        ShutdownJudgment.of(emptyList(), 6_000, waitMs = 0).outcome shouldBe ShutdownOutcome.quiet
        val notQuiet = ShutdownJudgment.of(emptyList(), 1_200, waitMs = 0)
        notQuiet.outcome shouldBe ShutdownOutcome.notQuiet
        notQuiet.logLine() shouldContain "1.2 s before the stop"
    }

    "with a wait, nothing in progress at its end is quiet, however recent the last request" {
        ShutdownJudgment.of(emptyList(), 100, waitMs = 10_000).outcome shouldBe ShutdownOutcome.quiet
    }

    "anything in progress is interrupted, named by its request line, wait or not" {
        val cut = listOf("POST:/kda/gedra/formDoc/save", "mail sent in the background")
        for (waitMs in listOf(0L, 10_000L)) {
            val judged = ShutdownJudgment.of(cut, 10, waitMs)
            judged.outcome shouldBe ShutdownOutcome.interrupted
            judged.logLine() shouldBe
                "Shutdown outcome: interrupted -- 2 cut off: POST:/kda/gedra/formDoc/save, mail sent in the background."
        }
    }

    "a pass runs every service, and one that fails does not stop the rest" {
        val ran = mutableListOf<String>()
        fun service(name: String, fails: Boolean = false) = object : ServiceInitializer {
            override val serviceName = name

            override fun onShutdown(cxt: KdrCxt) {
                ran.add(name)
                if (fails) throw IllegalStateException("$name could not close")
            }
        }
        val cxt = KdrCxt.mkSimpleCxt("shutdownPass")
        NodeShutdown.pass(listOf(cxt to listOf(service("a"), service("b", fails = true), service("c"))), "shutting down") { s, c ->
            s.onShutdown(c)
        }
        ran shouldBe listOf("a", "b", "c")
    }

    "activity is counted until it ends, a polled call is not, and its start is when the last request came" {
        val ticket = FrontendActivity.begin("POST:/test/save1921")
        val polled = FrontendActivity.begin("GET:/test/health1921").also { it.notActivity() }
        FrontendActivity.inProgress().map { it.what } shouldContain "POST:/test/save1921"
        FrontendActivity.inProgress().map { it.what } shouldNotContain "GET:/test/health1921"
        ticket.close()
        polled.close()
        FrontendActivity.inProgress().map { it.what } shouldNotContain "POST:/test/save1921"
        FrontendActivity.sinceLastStartMs().shouldNotBeNull() shouldBeLessThan 5_000
    }

    "a request that fails once the stop began is cut off, though it is no longer in progress" {
        val failed = FrontendActivity.begin("POST:/test/upload1921")
        val polled = FrontendActivity.begin("GET:/test/health1921b").also { it.notActivity() }
        failed.failedWhileStopping()
        polled.failedWhileStopping()
        failed.close()
        polled.close()
        FrontendActivity.cutOff() shouldContain "POST:/test/upload1921"
        FrontendActivity.cutOff() shouldNotContain "GET:/test/health1921b"
    }

    "the wait ends when what is in progress does, and gives up on time on what does not" {
        val ending = FrontendActivity.begin("POST:/test/ending1921")
        thread {
            Thread.sleep(200)
            ending.close()
        }
        FrontendActivity.awaitNone(5_000) shouldBe true

        val stuck = FrontendActivity.begin("POST:/test/stuck1921")
        val started = System.nanoTime()
        FrontendActivity.awaitNone(300) shouldBe false
        ((System.nanoTime() - started) / 1_000_000) shouldBeLessThan 2_000
        stuck.close()
    }
})
