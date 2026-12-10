package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfTaskSlot
import com.dynamicruntime.common.gedra.workflow.WfTemplateSlots
import com.dynamicruntime.common.gedra.workflow.WfTraitRef
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A trait a task only shows, once the form has a value for it (issue #2071): the page never sends, judges, or counts it. */
class OnlyWithValueTest {
    private fun ref(traitId: String, onlyShown: Boolean = false) = buildMap {
        put(WFD.traitId, traitId)
        put(WFD.required, false)
        put(WVF.schemaRef, "#/${SCH.dDefs}/ns.Data")
        if (onlyShown) put(WFD.onlyWithValue, true)
    }

    /** A core details view of a form with a score: its first task shows the score, and its second, [scoreToo], edits it. */
    private fun view(vararg first: Map<String, Any?>, scoreToo: Boolean = false): WorkflowView = parseWorkflowView(
        mapOf(
            WVF.found to true, WFD.workflowId to "details", WFD.entry to "coreDetails",
            SCH.dDefs to mapOf(
                "ns.Data" to mapOf(
                    SCH.type to SCT.kObject, SCH.required to listOf("text"),
                    SCH.properties to mapOf("text" to mapOf(SCH.type to SCT.string)),
                ),
            ),
            WFD.tasks to listOfNotNull(
                mapOf(
                    WFD.id to "all", WFD.label to "All", WFD.traits to first.toList(),
                    WFD.saves to listOf(mapOf(WFD.id to "save", WFD.label to "Save", WFD.kind to "edit")),
                    WVF.entries to listOf(mapOf(GE.traitId to "score", GE.data to mapOf("text" to "4"))),
                ),
                mapOf(
                    WFD.id to "scoring", WFD.label to "Scoring", WFD.traits to listOf(ref("score")),
                    WFD.saves to listOf(mapOf(WFD.id to "save", WFD.label to "Save", WFD.kind to "edit")),
                ).takeIf { scoreToo },
            ),
        ),
    )!!

    @Test
    fun itIsDrawnAndNotSent() {
        val view = view(ref("note"), ref("score", onlyShown = true))
        val task = view.tasks.single()
        assertEquals(listOf("note", "score"), task.traits.map { it.traitId })
        assertEquals(listOf("note"), view.savedTraits(task).map { it.traitId })
        assertEquals(listOf("note"), view.checkedTraits(task, isEdit = true).map { it.traitId })
        assertTrue(view.isEditable(task, isEdit = true))
        assertEquals("shown only once it has a value, read-only", taskTraitWords(task.traits[1]))
        assertEquals("optional", taskTraitWords(task.traits[0]))
        // Nothing but such a trait leaves nothing to edit.
        val only = view(ref("score", onlyShown = true))
        assertFalse(only.isEditable(only.tasks.single(), isEdit = true))
    }

    @Test
    fun itIsNeitherTheTasksUnsavedWorkNorItsStatus() {
        val view = view(ref("note"), ref("score", onlyShown = true), scoreToo = true)
        val (all, scoring) = view.tasks
        val stored = mapOf("score" to mapOf<String, Any?>("text" to "4"))
        // Changed in the task that edits it, and left without the field its data requires.
        val working = mapOf("score" to mapOf<String, Any?>("text" to "", "more" to "x"))
        assertFalse(taskUnsaved(all, working, stored))
        assertTrue(taskUnsaved(scoring, working, stored))
        assertTrue(localTaskStatus(all, working).complete)
        assertEquals(listOf("score"), localTaskStatus(scoring, working).missingTraits)
    }

    @Test
    fun theSlotEditorSetsItInPlaceOfRequired() {
        val step = WfTaskSlot("all", "All", listOf(WfTraitRef("note"), WfTraitRef("score")))
        val slots = WfTemplateSlots(null, "kdr:details", "Mine", listOf(step))
        fun WfTemplateSlots.score() = task("all")!!.traits.single { it.traitId == "score" }.let { it.required to it.onlyWithValue }
        val shown = slots.withTraitOnlyWithValue("all", "score", true)
        assertEquals(false to true, shown.score())
        // Kept as the list is reordered, and by a trait added beside it.
        assertEquals(false to true, shown.withTraitMoved("all", "score", -1).score())
        assertEquals(false to true, shown.withTaskTraits("all", listOf("score", "more")).score())
        assertEquals(false to false, shown.withTraitOnlyWithValue("all", "score", false).score())
        assertEquals(true to false, shown.withTraitRequired("all", "score", true).score())
        // Unchecked again, it is required as it was when checked; else as the workflow lists it, else not.
        assertEquals(true to false, shown.withTraitOnlyWithValue("all", "score", false, requiredWhenOff = true).score())
        assertTrue(requiredWhenShownOff(null, "all", "score", before = true))
        assertTrue(requiredWhenShownOff(slots, "all", "score", before = null))
        assertFalse(requiredWhenShownOff(slots, "all", "score", before = false))
        assertFalse(requiredWhenShownOff(shown, "all", "score", before = null))
        assertFalse(requiredWhenShownOff(null, "all", "score", before = null))
    }
}
