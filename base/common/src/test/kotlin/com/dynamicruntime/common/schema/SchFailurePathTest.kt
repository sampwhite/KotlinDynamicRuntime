package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe

/**
 * Reading a [SchFailure]'s path back as a location (issue #197). These are the pieces a form uses to put a
 * message beside the field that caused it, and they are covered here — plain data in, plain data out — rather
 * than through the browser, which is where the traversal that consumes them has to be checked.
 */
class SchFailurePathTest : StringSpec({

    fun failure(path: String) = SchFailure(path, SchFailCode.wrongType, "no")

    "a path is at or below itself" {
        isPathAtOrBelow("input.name", "input.name") shouldBe true
    }

    "a path is below its parents" {
        isPathAtOrBelow("input.name", "input") shouldBe true
        isPathAtOrBelow("input.contacts[1].handle", "input.contacts[1]") shouldBe true
        isPathAtOrBelow("input.contacts[1].handle", "input.contacts") shouldBe true
        isPathAtOrBelow("input.contacts[1].handle", "input") shouldBe true
    }

    "an array element is below its array" {
        isPathAtOrBelow("contacts[0]", "contacts") shouldBe true
    }

    // The reason nesting is decided on the separator rather than on startsWith: these all share a text prefix
    // with something they are not inside, and a naive check would clear or mark the wrong field.
    "a sibling sharing a text prefix is not below it" {
        isPathAtOrBelow("input.nameOfThing", "input.name") shouldBe false
        isPathAtOrBelow("contacts10[0]", "contacts1") shouldBe false
        isPathAtOrBelow("inputs.name", "input") shouldBe false
    }

    "a parent is not below its child" {
        isPathAtOrBelow("input", "input.name") shouldBe false
    }

    "everything is below the root" {
        isPathAtOrBelow("input.name", "") shouldBe true
        isPathAtOrBelow("", "") shouldBe true
    }

    "childKeyOf names the next key down" {
        childKeyOf("input.address.street", "input") shouldBe "address"
        childKeyOf("input.address", "input") shouldBe "address"
        childKeyOf("input.contacts[0].kind", "input") shouldBe "contacts"
        childKeyOf("name", "") shouldBe "name"
        childKeyOf("address.street", "") shouldBe "address"
    }

    // An index is not a key, and a path that is not below the prefix (or is the prefix) has no next key at
    // all -- both would otherwise be reported as an undeclared property of the object being rendered.
    "childKeyOf declines what is not a keyed child" {
        childKeyOf("contacts[0]", "contacts") shouldBe null
        childKeyOf("input", "input") shouldBe null
        childKeyOf("other.thing", "input") shouldBe null
        childKeyOf("inputs.name", "input") shouldBe null
    }

    "byPath groups every failure under its own path" {
        val fs = listOf(failure("a"), failure("b"), failure("a"))
        val grouped = fs.byPath()
        grouped.keys shouldContainExactlyInAnyOrder listOf("a", "b")
        grouped["a"]!!.size shouldBe 2
        grouped["b"]!!.size shouldBe 1
    }

    "atOrBelow selects a subtree" {
        val fs = listOf(
            failure("input.name"), failure("input.contacts"), failure("input.contacts[0].handle"),
            failure("other"),
        )
        fs.atOrBelow("input.contacts").map { it.path } shouldContainExactlyInAnyOrder
            listOf("input.contacts", "input.contacts[0].handle")
    }

    // The other half of "same line of the tree": a container's failure was computed from contents the edit
    // just changed. Supplying `input.name` is what brings `input` into existence, so the missing-`input`
    // complaint is stale the moment the child is filled in.
    "editing a child clears its ancestors" {
        val fs = listOf(failure("input"), failure("input.name"), failure("input.score"), failure("other"))
        fs.clearedAt("input.name").map { it.path } shouldContainExactlyInAnyOrder listOf("input.score", "other")
    }

    "clearing reaches ancestors through an array index" {
        val fs = listOf(failure("input.contacts"), failure("input"), failure("input.name"))
        fs.clearedAt("input.contacts[0].handle").map { it.path } shouldBe listOf("input.name")
    }

    "siblings survive in both directions" {
        val fs = listOf(failure("input.name"), failure("input.score"))
        fs.clearedAt("input.name").map { it.path } shouldBe listOf("input.score")
        fs.clearedAt("input.score").map { it.path } shouldBe listOf("input.name")
    }

    // The behavior the form depends on: editing a container drops the failures held against what is inside it,
    // because a removal re-indexes the rest, and the old failure would then point at whatever moved into place.
    "editing a container clears its descendants" {
        val fs = listOf(failure("contacts[0].handle"), failure("contacts[1].handle"), failure("name"))
        fs.clearedAt("contacts").map { it.path } shouldBe listOf("name")
    }

    "editing one leaf leaves its siblings alone" {
        val fs = listOf(failure("contacts[0].handle"), failure("contacts[1].handle"))
        fs.clearedAt("contacts[0].handle").map { it.path } shouldBe listOf("contacts[1].handle")
    }

    "clearing at the root clears everything" {
        listOf(failure("a"), failure("b[0]")).clearedAt("").shouldBeEmpty()
    }

    // The point of the whole exercise: the paths a display would build by walking the schema are the same
    // strings the validator puts on its failures. This drives real validation over a nested + list schema and
    // checks the reported paths against ones composed with childPath/indexPath, so the two cannot drift apart
    // without failing here.
    "reported paths match paths composed with childPath and indexPath" {
        val cxt = KdrCxt.mkSimpleCxt("test")
        val types = parseSchemaTypes(
            schemaDefs(cxt, "core") {
                type("Contact") {
                    type = SCT.kObject
                    property("handle", "The handle", required = true) { type = SCT.string }
                }
                type("Address") {
                    type = SCT.kObject
                    property("street", "The street", required = true) { type = SCT.string }
                }
                type("Form") {
                    type = SCT.kObject
                    property("address", "Where") { ref("Address") }
                    property("contacts", "How to reach") { type = SCT.array; items { ref("Contact") } }
                }
            },
            existingTypes = emptyMap(),
        )
        val failures = validate(
            types["core.Form"]!!,
            mapOf(
                "address" to mapOf<String, Any?>(),
                "contacts" to listOf(mapOf<String, Any?>(), mapOf("handle" to "ok")),
            ),
        )
        val root = ""
        failures.map { it.path } shouldContainExactlyInAnyOrder listOf(
            childPath(childPath(root, "address"), "street"),
            childPath(indexPath(childPath(root, "contacts"), 0), "handle"),
        )
    }

    // causedBy (issue #2139)

    /** Which of [after]'s failures at [paths] a change from [before], failing at [had], caused. */
    fun caused(before: Any?, after: Any?, had: List<String>, paths: List<String>) =
        paths.map { failure(it) }.causedBy(before, after) { had.map { failure(it) } }.map { it.path }

    "a failure the data already had, in a value left as it was, is not the change's" {
        val before = mapOf("a" to "bad", "b" to 1L, "rows" to listOf(mapOf("x" to 5L)))
        val after = mapOf("a" to "bad", "b" to 2L, "rows" to listOf(mapOf("x" to 5, "y" to 1)))
        caused(before, after, listOf("a", "rows[0].x"), listOf("a", "rows[0].x")).shouldBeEmpty()
        // Changed to another bad value, or not failing before, it is.
        caused(before, after, listOf("b"), listOf("b")) shouldBe listOf("b")
        caused(before, after, emptyList(), listOf("a")) shouldBe listOf("a")
        // A whole list is a value, changed with its rows.
        caused(before, after, listOf("rows"), listOf("rows")) shouldBe listOf("rows")
        // With nothing before, all are.
        caused(null, after, listOf("a"), listOf("a")) shouldBe listOf("a")
    }

    "the same place failing for another reason is a new failure" {
        val data = mapOf("a" to "bad")
        listOf(SchFailure("a", SchFailCode.notAllowed, "no")).causedBy(data, data) { listOf(failure("a")) }.size shouldBe 1
    }

    "a missing field matches one missing before, null or not there" {
        caused(mapOf("b" to 1), mapOf("a" to null, "b" to 2), listOf("a"), listOf("a")).shouldBeEmpty()
        caused(mapOf("a" to "x"), mapOf("b" to 2), listOf("a"), listOf("a")) shouldBe listOf("a")
    }

    "a field missing from a row stays excused only while the row is the one that was there" {
        fun left(before: Any?, after: Any?, path: String = "rows[0].owner") =
            caused(mapOf("rows" to before), mapOf("rows" to after), listOf(path), listOf(path))
        val desk = mapOf("item" to "desk", "cost" to 5L)
        left(listOf(desk), listOf(desk, mapOf("item" to "lamp"))).shouldBeEmpty()
        left(listOf(desk), listOf(desk + ("cost" to 6))).shouldBeEmpty()
        // Another row in its place, or one that had nothing filled in.
        val lamp = listOf(mapOf("item" to "lamp", "cost" to 7L))
        left(listOf(desk), lamp) shouldBe listOf("rows[0].owner")
        left(listOf(emptyMap<String, Any?>()), lamp) shouldBe listOf("rows[0].owner")
        left(listOf(emptyMap<String, Any?>()), listOf(emptyMap<String, Any?>())).shouldBeEmpty()
        // The innermost row is the one asked about, and a value inside an object of it will do.
        fun legs(vararg legs: Map<String, Any?>) = listOf(mapOf("legs" to legs.toList()))
        left(legs(desk, desk), legs(mapOf("item" to "lamp"), desk), "rows[0].legs[1].owner").shouldBeEmpty()
        left(legs(desk), legs(mapOf("item" to "lamp")), "rows[0].legs[0].owner") shouldBe listOf("rows[0].legs[0].owner")
        fun at(x: Int, y: Int) = listOf(mapOf("place" to mapOf("x" to x, "y" to y)))
        left(at(1, 2), at(3, 2)).shouldBeEmpty()
        left(at(1, 2), at(3, 4)) shouldBe listOf("rows[0].owner")
    }

    "the data before is judged only when there is something to judge" {
        emptyList<SchFailure>().causedBy(mapOf("a" to 1), mapOf("a" to 2)) { error("Not asked.") }.shouldBeEmpty()
    }

    "a path is read as the validator spells it, a key with a dot in it too" {
        val data = mapOf("a" to listOf(1L, mapOf("b.c" to 7L)), "a1" to 3L)
        valuesAtPath(data, "a[1].b.c") shouldBe listOf(7L)
        valuesAtPath(data, "a[0]") shouldBe listOf(1L)
        for (path in listOf("a[2]", "a[1].b", "a[x]", "a1.b", "z")) valuesAtPath(data, path).shouldBeEmpty()
        // Read two ways, it is both.
        valuesAtPath(mapOf("b.c" to 1L, "b" to mapOf("c" to 2L)), "b.c") shouldBe listOf(1L, 2L)
    }
})
