package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The pure steps of picking up a form from a site's markup (issue #1977): the page's controls read into each trait's
 * data, that data checked by the kernel's rules, each problem placed on the page, and the development report.
 */
class EmbedFormTest {
    /** A creation workflow's view as the server answers it: a task collecting a required inquiry, a name, and the type. */
    private val viewResults: Map<String, Any?> = mapOf(
        WVF.found to true,
        WFD.workflowId to "create",
        SCH.dDefs to mapOf(
            "t.Inquiry" to mapOf(
                SCH.type to "object",
                SCH.properties to mapOf(
                    "useCase" to mapOf(SCH.type to "string", SCH.maxLength to 40),
                    "seats" to mapOf(SCH.type to "integer", SCH.minimum to 1),
                    "agreed" to mapOf(SCH.type to "boolean"),
                    "topics" to mapOf(SCH.type to "array", SCH.items to mapOf(SCH.type to "string")),
                    "contact" to mapOf(
                        SCH.type to "object",
                        SCH.properties to mapOf("city" to mapOf(SCH.type to "string")),
                        SCH.required to listOf("city"),
                    ),
                ),
                SCH.required to listOf("useCase"),
            ),
            "t.Name" to mapOf(SCH.type to "object", SCH.properties to mapOf("name" to mapOf(SCH.type to "string"))),
            "t.Ftype" to mapOf(SCH.type to "object", SCH.properties to mapOf(GT.ftypeField to mapOf(SCH.type to "string"))),
            "t.Contact" to mapOf(
                SCH.type to "object",
                SCH.properties to mapOf("email" to mapOf(SCH.type to "string"), "phone" to mapOf(SCH.type to "string")),
                SCH.required to listOf("email"),
            ),
        ),
        WFD.tasks to listOf(
            mapOf(
                WFD.id to "start",
                WFD.traits to listOf(
                    mapOf(WFD.traitId to "kdr:name", WFD.required to false, WVF.schemaRef to "#/\$defs/t.Name"),
                    mapOf(WFD.traitId to GT.ftype, WFD.required to false, WVF.schemaRef to "#/\$defs/t.Ftype"),
                    mapOf(WFD.traitId to "inquiry", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Inquiry"),
                    mapOf(WFD.traitId to "contact", WFD.required to false, WVF.schemaRef to "#/\$defs/t.Contact"),
                ),
                WFD.saves to listOf(mapOf(WFD.id to "create", WFD.kind to "create")),
            ),
        ),
    )

    private val plan = planOf(embedViewOf(viewResults)!!, taskId = null, saveId = null, ftype = "interest")

    @Test
    fun eachKindOfControlIsReadAsTheValueItHolds() {
        val values = valuesOf(
            listOf(
                FormControl("inquiry.useCase", "textarea", "Grants"),
                FormControl("inquiry.seats", "number", "12"),
                FormControl("inquiry.agreed", "checkbox", "on", checked = true),
                FormControl("inquiry.topics", "checkbox", "news", checked = true),
                FormControl("inquiry.topics", "checkbox", "events", checked = false),
                FormControl("inquiry.topics", "checkbox", "jobs", checked = true),
                FormControl("size", "radio", "small", checked = false),
                FormControl("size", "radio", "large", checked = true),
                FormControl("color", "radio", "red", checked = false),
                FormControl("langs", "select-multiple", "", selected = listOf("en", "fr")),
                FormControl("none", "select-multiple", "", selected = emptyList()),
                FormControl("send", "submit", "Send"),
                FormControl("upload", "file", "c:\\fakepath\\a.pdf"),
                FormControl("inquiry.contact", "fieldset", ""),
                FormControl("total", "output", "3"),
            ),
        )
        assertEquals(
            mapOf(
                "inquiry.useCase" to "Grants",
                "inquiry.seats" to "12",
                // One checkbox is a yes or no; several under a name are the checked ones' values.
                "inquiry.agreed" to true,
                "inquiry.topics" to listOf("news", "jobs"),
                "size" to "large",
                "langs" to listOf("en", "fr"),
            ),
            values,
        )
    }

    @Test
    fun aLoneCheckboxForAListIsOneChoice() {
        assertTrue(isListField(plan, "inquiry.topics"))
        assertTrue(!isListField(plan, "inquiry.agreed"))
        val boxes = listOf(
            FormControl("inquiry.topics", "checkbox", "news", checked = true),
            FormControl("inquiry.agreed", "checkbox", "on"),
        )
        assertEquals(mapOf("inquiry.topics" to listOf("news"), "inquiry.agreed" to false), valuesOf(boxes) { isListField(plan, it) })
        val unticked = listOf(FormControl("inquiry.topics", "checkbox", "news", checked = false))
        assertEquals(emptyMap(), valuesOf(unticked) { isListField(plan, it) })
    }

    @Test
    fun namesBecomeEachTraitsDataByPath() {
        assertEquals("kdr:name" to "name", splitName("kdr:name.name"))
        assertEquals(listOf("items", 0, "qty"), pathSegments("items[0].qty"))
        // Not a field: no trait, no path, or a path that is not well formed.
        assertNull(splitName("email"))
        assertNull(splitName(".name"))
        assertNull(splitName("t.items[x]"))
        val data = dataByTrait(
            mapOf("inquiry.useCase" to "Grants", "inquiry.contact.city" to "Oslo", "t.items[1].qty" to "2", "email" to "x"),
        )
        assertEquals(
            mapOf(
                "inquiry" to mapOf("useCase" to "Grants", "contact" to mapOf("city" to "Oslo")),
                "t" to mapOf("items" to listOf(null, mapOf("qty" to "2"))),
            ),
            data,
        )
    }

    /** A trait the task only shows (issue #2071) is not the page's to send: its save would refuse it. */
    @Test
    fun aTraitTheTaskOnlyShowsIsNotCollected() {
        val score = mapOf(WFD.traitId to "score", WFD.required to false, WFD.onlyWithValue to true, WVF.schemaRef to "#/\$defs/t.Name")
        val name = mapOf(WFD.traitId to "kdr:name", WFD.required to false, WVF.schemaRef to "#/\$defs/t.Name")
        val task = mapOf(
            WFD.id to "start", WFD.traits to listOf(name, score), WFD.saves to listOf(mapOf(WFD.id to "create", WFD.kind to "create")),
            WVF.entries to listOf(mapOf(GE.traitId to "score", GE.data to mapOf("name" to "4"))),
        )
        val read = embedViewOf(viewResults + (WFD.tasks to listOf(task)))!!.tasks.single()
        assertEquals(listOf("kdr:name"), read.traits.map { it.traitId })
        // What it holds is still there for a page to show.
        assertEquals(mapOf<String, Any?>("name" to "4"), read.entries["score"])
    }

    @Test
    fun aFormIsCheckedByTheKernelsRulesAndCoercedForTheSave() {
        val good = checkForm(
            plan,
            dataByTrait(mapOf("inquiry.useCase" to "Grants", "inquiry.seats" to "12", "inquiry.contact.city" to "Oslo")),
        )
        assertEquals(emptyList(), good.problems.map { it.name })
        // The text a page holds is coerced as the schema says, and the fixed type is sent; the unused name is not.
        assertEquals(mapOf("useCase" to "Grants", "seats" to 12L, "contact" to mapOf("city" to "Oslo")), good.entries["inquiry"])
        assertEquals(mapOf(GT.ftypeField to "interest"), good.entries[GT.ftype])
        assertEquals(listOf(GT.ftype, "inquiry"), good.entries.keys.toList())

        val bad = checkForm(plan, dataByTrait(mapOf("inquiry.seats" to "0", "inquiry.contact.city" to "", "kdr:name.name" to "Ok")))
        // A required field left out, a number under its minimum, and a nested required field left empty.
        assertEquals(listOf("inquiry.contact.city", "inquiry.seats", "inquiry.useCase"), bad.problems.map { it.name }.sorted())
        assertTrue(bad.problems.all { it.message.isNotEmpty() })
    }

    @Test
    fun aRequiredTraitIsCheckedEvenWhenThePageSentNothingForIt() {
        val check = checkForm(plan, emptyMap())
        assertEquals(listOf("inquiry.useCase"), check.problems.map { it.name })
    }

    @Test
    fun anOptionalTraitLeftBlankIsNotSentButOneStartedIsChecked() {
        val blank = checkForm(plan, dataByTrait(mapOf("inquiry.useCase" to "Grants", "contact.email" to "", "contact.phone" to "")))
        assertEquals(emptyList(), blank.problems.map { it.name })
        assertEquals(listOf(GT.ftype, "inquiry"), blank.entries.keys.toList())
        val started = checkForm(plan, dataByTrait(mapOf("inquiry.useCase" to "Grants", "contact.phone" to "555")))
        assertEquals(listOf("contact.email"), started.problems.map { it.name })
        // A required trait is sent as it is: an unchecked box is its answer.
        val no = checkForm(plan, dataByTrait(mapOf("inquiry.useCase" to "Grants", "inquiry.agreed" to false)))
        assertEquals(false, no.entries["inquiry"]?.get("agreed"))
    }

    @Test
    fun theTypeThePageFixesIsSentWhateverAControlSays() {
        val check = checkForm(plan, dataByTrait(mapOf("inquiry.useCase" to "Grants", "${GT.ftype}.${GT.ftypeField}" to "other")))
        assertEquals(mapOf(GT.ftypeField to "interest"), check.entries[GT.ftype])
    }

    @Test
    fun aTaskCollectingByTypeChecksTheTypeThePageChose() {
        val ftypeTrait = mapOf(WFD.traitId to GT.ftype, WFD.required to false, WVF.schemaRef to "#/\$defs/t.Ftype")
        val inquiry = mapOf(WFD.traitId to "inquiry", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Inquiry")
        val name = mapOf(WFD.traitId to "kdr:name", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Name")
        val task = (viewResults[WFD.tasks] as List<*>).single() as Map<*, *>
        val byType = viewResults + (
            WFD.tasks to listOf(
                task + mapOf(
                    WFD.traits to listOf(ftypeTrait),
                    WVF.byFtype to listOf(
                        mapOf(FTYPE.ftypeId to "", WFD.traits to listOf(ftypeTrait)),
                        mapOf(FTYPE.ftypeId to "interest", WFD.traits to listOf(ftypeTrait, inquiry, name)),
                    ),
                ),
            )
        )
        val view = embedViewOf(byType)!!
        val chosen = planOf(view, null, null, null)
        val data = dataByTrait(mapOf("${GT.ftype}.${GT.ftypeField}" to "interest", "inquiry.useCase" to "Grants"))
        // The type chosen on the page brings its traits: the inquiry is checked and sent, and the name it requires too.
        val check = checkForm(chosen, data)
        assertEquals(emptyList(), check.problems.map { it.name })
        assertEquals(listOf(GT.ftype, "inquiry", "kdr:name"), check.entries.keys.toList())
        // No type chosen: only what the task collects for none.
        assertEquals(listOf(GT.ftype), chosen.traitsFor(emptyMap()).map { it.traitId })
        // A name is known if any type's traits have its field.
        assertEquals(emptyList(), unknownNames(chosen, listOf("inquiry.useCase", "kdr:name.name")))
        assertFailsWith<IllegalStateException> { planOf(view, null, null, "nope") }
    }

    @Test
    fun aProblemIsShownAtItsFieldOrTheNearestEnclosingOneThePageHas() {
        val places = setOf("inquiry.useCase", "inquiry.contact", "t.items")
        assertEquals("inquiry.useCase", placeOf("inquiry.useCase", places))
        assertEquals("inquiry.contact", placeOf("inquiry.contact.city", places))
        assertEquals("t.items", placeOf("t.items[0].qty", places))
        // Nothing on the page for it: the form's own error element.
        assertNull(placeOf("inquiry.seats", places))
        val shown = problemsByPlace(
            listOf(FormProblem("inquiry.useCase", "Required."), FormProblem("inquiry.seats", "Too small.")),
            places,
        )
        assertEquals(mapOf("inquiry.useCase" to "Required.", null to "inquiry.seats: Too small."), shown)
    }

    @Test
    fun theDevelopmentReportNamesMissingFieldsAndUnknownNames() {
        val mismatch = mismatchOf(plan, listOf("inquiry.seats", "inquiry.contact.city", "inquiry.nope", "other.x", "email"))
        assertEquals(listOf("inquiry.useCase"), mismatch.missing)
        assertEquals(listOf("inquiry.nope", "other.x", "email"), mismatch.unknown)
        assertTrue(mismatchOf(plan, listOf("inquiry.useCase", "kdr:name.name")).isEmpty)
        // An optional trait the page offers has its required fields reported; one it does not offer, nothing.
        assertEquals(listOf("contact.email"), mismatchOf(plan, listOf("inquiry.useCase", "contact.phone")).missing)
    }

    @Test
    fun aSavesRefusalIsShownOnTheFieldsItNames() {
        val problems = refusedProblems(
            listOf(
                mapOf(
                    GE.traitId to "inquiry", EP.failurePath to "data.useCase",
                    EP.failureMessage to "Taken.", EP.failureUserMessage to "Already used.",
                ),
                mapOf(GE.traitId to "inquiry", EP.failurePath to "data", EP.failureMessage to "Bad."),
                mapOf(EP.failurePath to "data.x", EP.failureMessage to "No trait."),
            ),
        )
        assertEquals(listOf("inquiry.useCase" to "Already used.", "inquiry" to "Bad."), problems.map { it.name to it.message })
    }

    @Test
    fun thePlanIsTheTaskAndSaveThatCreateUnlessThePageNamesThem() {
        assertEquals("start" to "create", plan.taskId to plan.saveId)
        val view = embedViewOf(viewResults)!!
        assertFailsWith<IllegalStateException> { planOf(view, "nope", null, null) }
        assertFailsWith<IllegalStateException> { planOf(view, null, "nope", null) }
        assertNull(embedViewOf(mapOf(WVF.found to false)))
    }
}
