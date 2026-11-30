package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GSRC
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The page as an ftype is chosen (issue #1904): what a task draws for the ftype its values hold, what a page opened with
 * one starts from, and what a save then sends. Maps in, model out.
 */
class WorkflowFtypeTest {
    private fun ref(traitId: String, required: Boolean = true) =
        mapOf(WFD.traitId to traitId, WFD.required to required, WVF.schemaRef to "#/${SCH.dDefs}/ns.${traitId.capitalize()}Data")

    private fun String.capitalize() = replaceFirstChar { it.uppercase() }

    private fun alternative(ftypeId: String?, vararg traits: Map<String, Any?>, settles: Boolean = false) = buildMap {
        ftypeId?.let {
            put(FTYPE.ftypeId, it)
            put(FTYPE.label, it.capitalize())
        }
        if (settles) put(WVF.settles, true)
        put(WFD.traits, traits.toList())
    }

    private val ftypeRef = mapOf(WFD.traitId to GT.ftype, WFD.required to false, WVF.schemaRef to "#/${SCH.dDefs}/ns.FtypeData")

    /** A creation view whose one task draws the ftype and collects its traits: leads ask, videos have a clip. */
    private fun view(fixed: Boolean = false, switches: Boolean = true): WorkflowView = parseWorkflowView(
        buildMap {
            put(WVF.found, true)
            put(WFD.workflowId, "make")
            put(WFD.entry, "creation")
            put(
                SCH.dDefs,
                listOf("Ftype", "Ask", "Contact", "Clip").associate { name ->
                    "ns.${name}Data" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("text" to mapOf(SCH.type to SCT.string)))
                },
            )
            put(
                WFD.tasks,
                listOf(
                    buildMap {
                        put(WFD.id, "start")
                        put(WFD.label, "Start")
                        put(WFD.traits, listOf(ftypeRef))
                        put(WFD.saves, listOf(mapOf(WFD.id to "create", WFD.label to "Create", WFD.kind to "create")))
                        if (switches) {
                            put(
                                WVF.byFtype,
                                listOf(
                                    alternative(null, ftypeRef),
                                    alternative("lead", ftypeRef, ref("ask"), ref("contact")),
                                    alternative("video", ftypeRef, ref("contact", required = false), ref("clip"), settles = true),
                                ),
                            )
                            val clipDefault = mapOf(GE.traitId to "clip", GE.data to mapOf("text" to "Ada"), GE.source to GSRC.prefill)
                            put(WVF.entries, listOf(clipDefault))
                        }
                    },
                ),
            )
            if (fixed) put(WVF.fixedTraits, listOf(GT.ftype))
        },
    )!!

    private fun chosen(type: String) = mapOf(GT.ftype to mapOf<String, Any?>(GT.ftypeField to type))

    private fun drawnIds(view: WorkflowView, values: Map<String, Map<String, Any?>>): List<Pair<String, Boolean>> =
        drawnFor(view, values).tasks.single().traits.map { it.traitId to it.required }

    @Test
    fun aTaskDrawsTheTraitsOfTheFtypeChosen() {
        val view = view()
        assertEquals(listOf(GT.ftype to false), drawnIds(view, emptyMap()))
        assertEquals(listOf(GT.ftype to false, "ask" to true, "contact" to true), drawnIds(view, chosen("lead")))
        assertEquals(listOf(GT.ftype to false, "contact" to false, "clip" to true), drawnIds(view, chosen("video")))
        // One it does not offer: what the task arrived with.
        assertEquals(listOf(GT.ftype to false), drawnIds(view, chosen("nosuch")))
        // A view with nothing to switch is drawn as it is.
        val plain = view(switches = false)
        assertSame(plain, drawnFor(plain, chosen("lead")))
    }

    @Test
    fun everyTraitASwitchMayDrawIsSeededFromTheView() {
        val view = view()
        assertEquals(listOf(GT.ftype, "ask", "contact", "clip"), view.tasks.single().allTraits.map { it.traitId })
        // A default of a trait only the video brings is seeded, ready for when it is drawn.
        assertEquals(mapOf("clip" to mapOf<String, Any?>("text" to "Ada")), prefillPresentationOf(view).working)
    }

    @Test
    fun aPageOpenedWithAnFtypeStartsWithItChosen() {
        val view = view()
        assertEquals(chosen("lead"), withGivenFtype(view, emptyMap(), "lead"))
        // Not one the page does not offer, not over a stored one, and not without one.
        assertEquals(emptyMap(), withGivenFtype(view, emptyMap(), "nosuch"))
        assertEquals(chosen("video"), withGivenFtype(view, chosen("video"), "lead"))
        assertEquals(emptyMap(), withGivenFtype(view, emptyMap(), null))
        assertEquals(emptyMap(), withGivenFtype(view(switches = false), emptyMap(), "lead"))
    }

    @Test
    fun theFormSaysWhenAnFtypeCannotBeChangedLater() {
        val view = view()
        val task = view.tasks.single()
        assertEquals(mapOf("video" to "Video"), task.settlingFtypes)
        // Said while such an ftype is chosen, and only while the page is edited.
        assertEquals(
            "Once the form is saved, its type stays Video and can't be changed.", ftypeNote(view, task, chosen("video"), editable = true),
        )
        assertEquals(null, ftypeNote(view, task, chosen("lead"), editable = true))
        assertEquals(null, ftypeNote(view, task, emptyMap(), editable = true))
        assertEquals(null, ftypeNote(view, task, chosen("video"), editable = false))
        // A client's words, over the ftype's label.
        val words = FtypeWords(settles = "Fixed as ${'$'}{type}.", settled = "Fixed.")
        assertEquals("Fixed as Video.", ftypeNote(view, task, chosen("video"), editable = true, words))
        // A form whose ftype is settled says so, whatever its values hold.
        val fixed = view(fixed = true)
        assertEquals("Fixed.", ftypeNote(fixed, fixed.tasks.single(), chosen("lead"), editable = true, words))
        assertEquals(null, ftypeNote(fixed, fixed.tasks.single(), chosen("lead"), editable = false, words))
    }

    @Test
    fun aSaveSendsOnlyTheTraitsOfTheFtypeChosen() {
        // What was typed for a lead, then a switch to a video: the lead's answer stays on the page, and is not sent.
        val values = chosen("video") + mapOf(
            "ask" to mapOf<String, Any?>("text" to "A demo?"),
            "contact" to mapOf("text" to "ada@x.test"),
            "clip" to mapOf("text" to "Ada"),
        )
        val drawn = drawnFor(view(), values)
        val saved = drawn.savedTraits(drawn.tasks.single()).map { it.traitId }.toSet()
        val sent = workflowSaveEntries(values.filterKeys { it in saved }).map { it[GE.traitId] }
        assertEquals(listOf(GT.ftype, "contact", "clip"), sent)
        // A settled ftype is not sent, and the task's other traits are still edited.
        val fixed = drawnFor(view(fixed = true), values)
        assertTrue(GT.ftype !in fixed.savedTraits(fixed.tasks.single()).map { it.traitId })
        assertTrue(fixed.isEditable(fixed.tasks.single(), isEdit = false))
    }
}
