package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Instant

/**
 * `stampWhen` (issue #2032): the time a condition became true, stamped into a derived date-time, kept while the
 * condition holds, and cleared when it does not; judged against the entry's data as stored before the write, never what
 * the caller sent. And the usages it refuses for the type it is on. Pure: parsed types and a plain context, no node.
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

    "a recompute keeps every stamp, and stamps only a true condition stored without one" {
        val held = mapOf("released" to true, "releasedAt" to "2026-11-01T10:00:00Z")
        write(held, held) shouldBe held
        write(mapOf("released" to true), mapOf("released" to true))["releasedAt"].shouldBeInstanceOf<Instant>()
    }

    "a usage that cannot run on its type is refused" {
        problems(released).shouldBeEmpty()
        problems(dataType(stampWhen("plainAt", "released"))).single() shouldContain "is not 'g-derived'"
        problems(dataType(stampWhen("releasedOn", "released"))).single() shouldContain "is not a date and time"
        problems(dataType(stampWhen("missing", "released"))).single() shouldContain "declares no property 'missing'"
        problems(dataType(stampWhen("releasedAt", "released &&"))).single() shouldContain "does not parse"
        problems(dataType(stampWhen("releasedAt", "shipped"))).single() shouldContain "reads 'shipped'"
        problems(dataType(stampWhen("releasedAt", "releasedAt != null"))).single() shouldContain "the value it computes"
    }
})
