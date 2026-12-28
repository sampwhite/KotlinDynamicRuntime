package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * `stampWhen` (issue #2032): the time a condition became true, stamped into a derived date-time by the write that makes
 * it true, kept while the condition holds, and cleared when it does not; judged against the entry's data as stored before
 * the write, never what the caller sent. And the usages it refuses for the type it is on. Pure: parsed types and a plain context, no node.
 */
class StampWhenTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("stampWhenTest")
    val creations = mapOf(SWHEN.fn to StampWhenCreation, CVF.fn to ComputeValueCreation)

    /** A data type with a yes/no, derived targets of several kinds, and [usages] as its `g-onWrite`. */
    fun dataType(vararg usages: Map<String, Any?>): SchType = parseSchemaTypes(
        schemaDefs(cxt, "t") {
            type("Data") {
                type = SCT.kObject
                property("released", "Whether it is released.") { type = SCT.boolean }
                property("note", "Some text.")
                property("releasedAt", "When it was released.") {
                    dateTime()
                    derived = true
                }
                property("releasedOn", "The day it was released.") {
                    dayOnlyDate()
                    derived = true
                }
                property("plainAt", "A date-time anyone may set.") { dateTime() }
                property("savedBy", "Who saved it.") { writers() }
                onWrite(*usages)
            }
        },
    ).getValue("t.Data")

    fun functions(type: SchType) = resolveWriteFunctions(cxt, creations, type).mapNotNull { it.function }
    fun problems(type: SchType) = resolveWriteFunctions(cxt, creations, type).mapNotNull { it.problem }
    val released = dataType(stampWhen("releasedAt", "released"))
    fun write(data: Map<String, Any?>, stored: Map<String, Any?>?) = runWriteFunctions(cxt, functions(released), data, stored)

    "a condition turning true is stamped with the context's time, to the millisecond" {
        val before = cxt.now().toEpochMilliseconds()
        val stamped = write(mapOf("released" to true), null)["releasedAt"]
        stamped.shouldBeInstanceOf<Instant>()
        (stamped.toEpochMilliseconds() in before..cxt.now().toEpochMilliseconds()) shouldBe true
        Instant.fromEpochMilliseconds(stamped.toEpochMilliseconds()) shouldBe stamped
    }

    "a stamp is kept while the condition holds, and cleared when it does not" {
        val held = "2026-11-01T10:00:00Z"
        write(mapOf("released" to true, "note" to "edited"), mapOf("released" to true, "releasedAt" to held))["releasedAt"] shouldBe held
        write(mapOf("released" to false, "releasedAt" to held), mapOf("released" to true, "releasedAt" to held))
            .containsKey("releasedAt") shouldBe false
        // Left out, or not exactly true, is not true.
        write(mapOf("note" to "x"), mapOf("released" to true, "releasedAt" to held)).containsKey("releasedAt") shouldBe false
    }

    "the stamp is the stored one, never what the caller sent" {
        val sent = "2020-01-01T00:00:00Z"
        // A new entry: the caller's time is replaced with now.
        write(mapOf("released" to true, "releasedAt" to sent), null)["releasedAt"].toString() shouldNotBe sent
        // An edit that drops the stamp keeps it, and one that changes it is put back.
        val held = "2026-11-01T10:00:00Z"
        write(mapOf("released" to true), mapOf("released" to true, "releasedAt" to held))["releasedAt"] shouldBe held
        write(mapOf("released" to true, "releasedAt" to sent), mapOf("released" to true, "releasedAt" to held))["releasedAt"] shouldBe held
        // Released again after being unreleased: a new time, not the old one.
        write(mapOf("released" to true), mapOf("released" to false))["releasedAt"].shouldBeInstanceOf<Instant>()
    }

    "a recompute keeps every stamp, and sets none" {
        val held = mapOf("released" to true, "releasedAt" to "2026-11-01T10:00:00Z")
        write(held, held) shouldBe held
        val unstamped = mapOf("released" to true)
        write(unstamped, unstamped) shouldBe unstamped
    }

    "an edit leaves a missing stamp missing where the condition was true already" {
        val unstamped = mapOf("released" to true)
        write(mapOf("released" to true, "note" to "edited"), unstamped).containsKey("releasedAt") shouldBe false
        // Whatever the caller sends for it.
        write(mapOf("released" to true, "releasedAt" to "2020-01-01T00:00:00Z"), unstamped).containsKey("releasedAt") shouldBe false
    }

    "what was true already is judged with the computed values as they come out now" {
        // The stamp is of a computed total passing 100. The stored total is from an older formula, or from before there was one.
        val type = parseSchemaTypes(
            schemaDefs(cxt, "c") {
                type("Data") {
                    type = SCT.kObject
                    property("amount", "An amount.") { type = SCT.number }
                    property("note", "Some text.")
                    property("total", "Twice the amount.") {
                        type = SCT.number
                        derived = true
                    }
                    property("largeAt", "When it became large.") {
                        dateTime()
                        derived = true
                    }
                    onWrite(computeValue("total", "amount * 2"), stampWhen("largeAt", "total > 100"))
                }
            },
        ).getValue("c.Data")
        fun run(data: Map<String, Any?>, stored: Map<String, Any?>) = runWriteFunctions(cxt, functions(type), data, stored)
        fun Map<String, Any?>.stamped() = containsKey("largeAt")

        // The corrected formula makes it large: no event, at a recompute or at an edit that comes first.
        val old = mapOf("amount" to 80, "total" to 80)
        run(old, old).let { it["total"] to it.stamped() } shouldBe (160L to false)
        run(old + ("note" to "x"), old).stamped() shouldBe false
        run(old + ("note" to "x"), old - "total").stamped() shouldBe false
        // The stored total says large and the formula no longer does, so an edit that makes it large is the event.
        run(mapOf("amount" to 70), mapOf("amount" to 40, "total" to 120)).stamped() shouldBe true
    }

    "a condition over days comes out on a save, which has them coerced, as it does from stored data" {
        val type = parseSchemaTypes(
            schemaDefs(cxt, "d") {
                type("Data") {
                    type = SCT.kObject
                    property("due", "The day it is due.") { dayOnlyDate() }
                    property("done", "The day it was done.") { dayOnlyDate() }
                    property("onTime", "Whether it was done on the day.") {
                        type = SCT.boolean
                        derived = true
                    }
                    property("onTimeAt", "When it was known.") {
                        dateTime()
                        derived = true
                    }
                    onWrite(computeValue("onTime", "due == done"), stampWhen("onTimeAt", "due == done"))
                }
            },
        ).getValue("d.Data")
        val data = coerceAndValidate(type, mapOf("due" to "2026-11-02", "done" to "2026-11-02")).value.toJsonMapOrEmpty()
        data["due"].shouldBeInstanceOf<LocalDate>()
        val out = runWriteFunctions(cxt, functions(type), data, mapOf("due" to "2026-11-02"))
        (out["onTime"] to out["due"]) shouldBe (true to "2026-11-02")
        out["onTimeAt"].shouldBeInstanceOf<Instant>()
    }

    "a usage that cannot run on its type is refused" {
        problems(released).shouldBeEmpty()
        problems(dataType(stampWhen("plainAt", "released"))).single() shouldContain "is not 'g-derived'"
        problems(dataType(stampWhen("releasedOn", "released"))).single() shouldContain "is not a date and time"
        problems(dataType(stampWhen("missing", "released"))).single() shouldContain "declares no property 'missing'"
        problems(dataType(stampWhen("releasedAt", "released &&"))).single() shouldContain "does not parse"
        problems(dataType(stampWhen("releasedAt", "shipped"))).single() shouldContain "reads 'shipped'"
        problems(dataType(stampWhen("releasedAt", "savedBy != null"))).single() shouldContain "only after the functions have run"
        problems(dataType(stampWhen("releasedAt", "releasedAt != null"))).single() shouldContain "the value it computes"
    }
})
