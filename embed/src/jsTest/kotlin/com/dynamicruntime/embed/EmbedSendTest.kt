package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.webapp.ApiError
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A form that edits one that exists (issue #2029): the plan of an `edit` save, the controls filled from the form's data,
 * the page's lists closed up, and the calls a submit makes -- engaging a `normal` workflow's form once, then saving.
 */
@OptIn(DelicateCoroutinesApi::class)
class EmbedSendTest {
    private val formId = "gd.fd.grants.7"

    /** A normal workflow's view asked against a form: a task listing a budget's lines, with the form's current lines. */
    private fun viewResults(engaged: Boolean, lines: List<Map<String, Any?>> = emptyList()): Map<String, Any?> = mapOf(
        WVF.found to true,
        WFD.workflowId to "budget",
        WFD.entry to "normal",
        WVF.engaged to engaged,
        SCH.dDefs to mapOf(
            "t.Budget" to mapOf(
                SCH.type to "object",
                SCH.properties to mapOf(
                    "lines" to mapOf(
                        SCH.type to "array",
                        SCH.items to mapOf(
                            SCH.type to "object",
                            SCH.properties to mapOf("item" to mapOf(SCH.type to "string"), "cost" to mapOf(SCH.type to "integer")),
                            SCH.required to listOf("item"),
                        ),
                    ),
                ),
                SCH.required to listOf("lines"),
            ),
        ),
        WFD.tasks to listOf(
            mapOf(
                WFD.id to "list",
                WFD.traits to listOf(mapOf(WFD.traitId to "budget", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Budget")),
                WFD.saves to listOf(mapOf(WFD.id to "saveBudget", WFD.kind to "edit")),
                WVF.entries to listOf(mapOf(GE.traitId to "budget", GE.data to mapOf("lines" to lines))),
            ),
        ),
    )

    private fun planFor(engaged: Boolean, lines: List<Map<String, Any?>> = emptyList()): EmbedPlan =
        planOf(embedViewOf(viewResults(engaged, lines))!!, null, null, null, formId)

    /** Calls that record what was asked of them, and answer as [onSave] says. */
    private class Recorded(val onSave: (Map<String, Map<String, Any?>>) -> Map<String, Any?>) : FormCalls {
        val log = mutableListOf<String>()
        var sent: Map<String, Map<String, Any?>>? = null

        override suspend fun engage(client: String, workflowId: String, gedraId: String) {
            log.add("engage $client $workflowId $gedraId")
        }

        override suspend fun save(client: String, plan: EmbedPlan, entries: Map<String, Map<String, Any?>>): Map<String, Any?> {
            log.add("save $client ${plan.workflowId} ${plan.taskId} ${plan.saveId} ${plan.gedraId}")
            sent = entries
            return onSave(entries)
        }
    }

    private val savedEdit: (Map<String, Map<String, Any?>>) -> Map<String, Any?> = { mapOf(WSF.saved to true, GDF.gedraId to formId) }

    @Test
    fun aFormWithAnIdPlansTheTasksEditSave() {
        val plan = planFor(engaged = true, lines = listOf(mapOf("item" to "Paint", "cost" to 120L)))
        assertEquals(Triple("list", "saveBudget", formId), Triple(plan.taskId, plan.saveId, plan.gedraId))
        assertFalse(plan.engage)
        assertEquals(mapOf("budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120L)))), plan.current)
        // Not engaged yet, the form is engaged before it saves.
        assertTrue(planFor(engaged = false).engage)
        // Without an id, the same view has nothing that creates a form.
        assertFailsWith<IllegalStateException> { planOf(embedViewOf(viewResults(true))!!, null, null, null) }
    }

    @Test
    fun anEditSaveSendsTheFormsIdAndNamesItInTheItem() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val values = mapOf("budget.lines[0].item" to "Paint", "budget.lines[0].cost" to "120")
        val sent = sendForm(calls, "grants", planFor(engaged = true), values)
        assertEquals(listOf("save grants budget list saveBudget $formId"), calls.log)
        assertEquals(mapOf("budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120L)))), calls.sent)
        assertEquals(mapOf(GDF.gedraId to formId), assertIs<FormSent.Saved>(sent).item)
    }

    @Test
    fun aFormNotInItsWorkflowIsEngagedOnceThenSaved() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val plan = planFor(engaged = false)
        val values = mapOf("budget.lines[0].item" to "Paint")
        assertIs<FormSent.Saved>(sendForm(calls, "grants", plan, values))
        assertIs<FormSent.Saved>(sendForm(calls, "grants", plan, values))
        val save = "save grants budget list saveBudget $formId"
        assertEquals(listOf("engage grants budget $formId", save, save), calls.log)
        // Nothing is engaged or saved while the page's own check finds a problem.
        val idle = Recorded(savedEdit)
        assertIs<FormSent.Invalid>(sendForm(idle, "grants", planFor(engaged = false), mapOf("budget.lines[0].cost" to "5")))
        assertEquals(emptyList(), idle.log)
    }

    @Test
    fun aRefusedSaveIsShownOnTheFieldsItNamesAsThePageNumbersThem() = GlobalScope.promise {
        val calls = Recorded {
            throw ApiError(
                "Refused.", false, 400, null, null,
                mapOf(
                    EP.failures to listOf(
                        mapOf(GE.traitId to "budget", EP.failurePath to "data.lines[1].cost", EP.failureMessage to "Too much."),
                    ),
                ),
            )
        }
        // The page removed its row 1, so the data's row 1 is the page's row 2.
        val values = mapOf("budget.lines[0].item" to "Paint", "budget.lines[2].item" to "Brushes", "budget.lines[2].cost" to "900")
        val sent = assertIs<FormSent.Invalid>(sendForm(calls, "grants", planFor(engaged = true), values))
        assertEquals(listOf("budget.lines[2].cost" to "Too much."), sent.problems.map { it.name to it.message })
        // A refusal naming no field is the page's failure to show.
        val plain = Recorded { throw ApiError("Not eligible.", false, 400, null, null) }
        assertFailsWith<ApiError> { sendForm(plain, "grants", planFor(engaged = true), values) }
    }

    @Test
    fun rowsWithALineRemovedOrLeftBlankAreClosedUp() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val values = mapOf(
            "budget.lines[0].item" to "Paint", "budget.lines[0].cost" to "120",
            // Row 1 was removed; row 2 was added and left blank.
            "budget.lines[2].item" to "", "budget.lines[2].cost" to "",
            "budget.lines[3].item" to "Brushes", "budget.lines[3].cost" to "40",
        )
        sendForm(calls, "grants", planFor(engaged = true), values)
        val lines = listOf(mapOf("item" to "Paint", "cost" to 120L), mapOf("item" to "Brushes", "cost" to 40L))
        assertEquals(mapOf("budget" to mapOf("lines" to lines)), calls.sent)
        // A problem in a row is shown at the row's controls as the page numbers them.
        val missing = checkPage(planFor(engaged = true), mapOf("budget.lines[0].item" to "Paint", "budget.lines[4].cost" to "3"))
        assertEquals(listOf("budget.lines[4].item"), missing.problems.map { it.name })
        // Every row removed: the list the layout requires is missing, at the list.
        val none = checkPage(planFor(engaged = true), mapOf("budget.lines[0].item" to ""))
        assertEquals(listOf("budget.lines"), none.problems.map { it.name })
    }

    @Test
    fun rowNumbersMapBothWaysAndNestedListsAreClosedUpToo() {
        val rows = RowIndexes.of(mapOf("t.g[1].m[3]" to "a", "t.g[1].m[5]" to "b", "t.g[4].m[0]" to "", "t.x" to "y"))
        assertEquals("t.g[0].m[1]", rows.toDense("t.g[1].m[5]"))
        assertNull(rows.toDense("t.g[4].m[0]"))
        assertEquals("t.g[1].m[5]", rows.toPage("t.g[0].m[1]"))
        assertEquals("t.x", rows.toPage("t.x"))
        // A row the page does not have keeps its number.
        assertEquals("t.g[7]", rows.toPage("t.g[7]"))
        // A lone checkbox is yes or no either way, so a row of them left unticked is kept; empty text alone is blank.
        val boxes = RowIndexes.of(mapOf("t.r[0].coming" to true, "t.r[1].coming" to false, "t.r[2].note" to "", "t.r[3].coming" to false))
        assertEquals("t.r[1].coming", boxes.toDense("t.r[1].coming"))
        assertNull(boxes.toDense("t.r[2].note"))
        assertEquals("t.r[2].coming", boxes.toDense("t.r[3].coming"))
    }

    @Test
    fun controlsAreFilledFromTheFormsData() {
        val values = controlValuesOf(
            mapOf(
                "budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120.0))),
                "inquiry" to mapOf("topics" to listOf("a", "c"), "agreed" to true, "kind" to "big"),
            ),
        )
        assertEquals("Paint", values["budget.lines[0].item"])
        assertEquals(listOf("a", "c"), values["inquiry.topics"])

        fun fill(kind: String, name: String, value: String = "", checked: Boolean = false) =
            filledControl(FormControl(name, kind, value, checked), values[name])
        assertEquals("120", fill("number", "budget.lines[0].cost").value)
        assertTrue(fill("checkbox", "inquiry.topics", "c").checked)
        assertFalse(fill("checkbox", "inquiry.topics", "b", checked = true).checked)
        assertTrue(fill("checkbox", "inquiry.agreed", "on").checked)
        assertTrue(fill("radio", "inquiry.kind", "big").checked)
        assertFalse(fill("radio", "inquiry.kind", "small", checked = true).checked)
        assertEquals(listOf("a", "c"), fill("select-multiple", "inquiry.topics").selected)
        // A list is no text box's value, and a button is left as it is.
        assertEquals("kept", fill("text", "inquiry.topics", "kept").value)
        assertEquals("Go", filledControl(FormControl("x.y", "submit", "Go"), "z").value)
    }
}
