package com.dynamicruntime.perf

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrTimer
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.kdn.Startup
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/**
 * The spans a create is timed with (issue #1990), held by name and nesting, never by duration: what the create harness
 * reports by, so a renamed or moved span breaks here rather than leaving a hole in its report. And the scenario itself:
 * a counted create's number is filled by the server.
 */
class CreateTimingTest : StringSpec({
    // An instance of its own: devHarness has no shared test instances, and this is its one booting test.
    val cxt: KdrCxt = Startup.mkTestBootCxt("createTiming1990", "createTiming1990")
    val both = CreateScenario(cxt, "ctime1990", CreateVariant.both)
    val bothOwner = both.owner("pat@ctime1990.test")
    val plain = CreateScenario(cxt, "ptime1990", CreateVariant.plain)
    val plainOwner = plain.owner("pat@ptime1990.test")

    fun KdrTimer.Span.at(vararg path: String): KdrTimer.Span =
        path.fold(this) { span, name -> span.children[name].shouldNotBeNull() }

    for (path in CreatePath.entries) {
        "a create by ${path.name} with a unique name and a counter: the counter's transaction, then the write and its hooks" {
            val handler = both.create(bothOwner, path.ordinal + 1, path)
            val root = handler.timer.shouldNotBeNull().root
            root.children.keys shouldContainAll listOf("beforeTiming", "input", "handler", "envelope", "send")
            val create = root.at("handler")
            create.children.keys shouldContainAll listOf("create.check", "create.planLimit", "create.counterIds", "create.insert")
            create.at("create.counterIds", "tran issueCounterId").children.keys shouldContain "sql uGedraCounters"
            val write = create.at("create.insert", "tran createGedra")
            write.children.keys shouldContainAll listOf("tran.lock", "sql iGedraData", "hook UniqueClaimHook", "hook CounterClaimHook")
            // The new gedra's lock row is inserted first, so its lock is taken once, with one commit, and the row it
            // just wrote is not read back (issue #1997).
            write.at("tran.insertLockRow").count shouldBe 1
            write.at("tran.lock").count shouldBe 1
            write.at("db.commit").count shouldBe 1
            write.children.keys shouldNotContain "sql qGedraDataTran"
            // The workflow's save answers with its result around the form; the plain create, with the form.
            val env = handler.rptResponseData?.jsonMap().orEmpty()
            val item = (env[EP.results].toJsonMapOrEmpty()[EP.item] ?: env[EP.item]).toJsonMapOrEmpty()
            val number = item[GDF.entries].toJsonListOfMaps()
                .single { it[GE.traitId] == PERF.numberTrait }[GE.data].toJsonMapOrEmpty()[PERF.number]
            number.toString() shouldStartWith "R-"
        }
    }

    "a plain create issues no id" {
        val create = plain.create(plainOwner, 1, CreatePath.workflow).timer.shouldNotBeNull().root.at("handler")
        create.children.keys shouldNotContain "create.counterIds"
        create.at("create.insert", "tran createGedra").children.keys shouldContain "sql iGedraData"
    }
})
