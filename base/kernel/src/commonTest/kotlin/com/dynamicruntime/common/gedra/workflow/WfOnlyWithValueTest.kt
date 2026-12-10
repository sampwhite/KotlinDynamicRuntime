package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.FTypeDef
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.overlay.MCH
import com.dynamicruntime.common.overlay.mergeOverlay
import com.dynamicruntime.common.util.toJsonListOfMaps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A trait a task shows only once the form has a value for it (issue #2071): what is written, read, drawn, and refused. */
class WfOnlyWithValueTest {
    private val cxt = LiteCxt()

    private fun def(entry: WfEntry = WfEntry.coreDetails, build: WfTaskBuilder.() -> Unit) =
        parseWfDef(cxt, WfDefBuilder("details", entry).apply { task("all", "All", build) }.build())

    /** Core details: a name, an optional budget anyone fills in, and a score another workflow collects. */
    private val details = def {
        trait("name")
        trait("budget", required = false)
        trait("score", onlyWithValue = true)
        save("save", "Save", WfSaveKind.edit)
        layout(listOf("score", "name"))
    }

    private fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))

    private fun refusal(entry: WfEntry = WfEntry.coreDetails, build: WfTaskBuilder.() -> Unit): String =
        assertFailsWith<KdrException> { def(entry, build) }.message.orEmpty()

    @Test
    fun theKeyMakesATraitOptionalAndRoundTrips() {
        val task = details.tasks.single()
        assertEquals(listOf("name"), task.requiredTraitIds)
        assertEquals(listOf("name", "budget"), task.savedTraitIds)
        assertEquals(listOf(false, false, true), task.traits.map { it.onlyWithValue })
        assertEquals(details.toJsonMap(), parseWfDef(cxt, details.toJsonMap()).toJsonMap())
        // Written only where it is so, and read with `required` absent as optional.
        assertEquals(mapOf<String, Any?>(WFD.traitId to "a", WFD.required to true), WfTraitRef("a").toJsonMap())
        val bare = WfTraitRef.of(mapOf(WFD.traitId to "score", WFD.onlyWithValue to true))
        assertEquals(mapOf(WFD.traitId to "score", WFD.required to false, WFD.onlyWithValue to true), bare.toJsonMap())
    }

    @Test
    fun itIsShownOnlyOnceTheFormHasAValue() {
        val task = details.tasks.single()
        fun shown(vararg entries: Map<String, Any?>) = task.shownFor(entries.toList()).displayOrder
        assertEquals(listOf("name", "budget"), shown())
        // An entry is not a value: another form that draws the trait stores an empty one untouched.
        assertEquals(listOf("name", "budget"), shown(entry("score")))
        assertEquals(listOf("name", "budget"), shown(entry("score", "points" to null)))
        assertEquals(listOf("score", "name", "budget"), shown(entry("score", "points" to 4)))
        // A value like `false` or zero is one.
        assertEquals(listOf("score", "name", "budget"), shown(entry("score", "passed" to false)))
        // Empty text, an emptied list, and an object holding nothing are not.
        val nothing = entry("score", "note" to " ", "rows" to emptyList<Any?>(), "more" to mapOf("a" to null))
        assertEquals(listOf("name", "budget"), shown(nothing))
        assertEquals(listOf("score", "name", "budget"), shown(entry("score", "rows" to listOf(mapOf("points" to 2)))))
        // Nor is a field the server fills in itself, a derived total, say: what is around it decides.
        val filled = { traitId: String -> if (traitId == "score") setOf("total") else emptySet() }
        assertEquals(listOf("name", "budget"), task.shownFor(listOf(entry("score", "total" to 0)), filled).displayOrder)
        val given = entry("score", "total" to 0, "points" to 1)
        assertEquals(listOf("score", "name", "budget"), task.shownFor(listOf(given), filled).displayOrder)
        // Nothing to leave out: the task itself.
        val plain = def { trait("name"); save("save", "Save", WfSaveKind.edit) }.tasks.single()
        assertSame(plain, plain.shownFor(emptyList()))
    }

    @Test
    fun whatNoTaskCouldMeanIsRefused() {
        assertTrue(
            refusal { trait("name"); trait("score", required = true, onlyWithValue = true); save("save", "Save", WfSaveKind.edit) }
                .contains("requires the trait 'score' and shows it only once it has a value"),
        )
        assertTrue(refusal { trait("score", onlyWithValue = true); save("save", "Save", WfSaveKind.edit) }.contains("nothing to save"))
        assertTrue(
            refusal(WfEntry.creation) { trait("name"); trait("score", onlyWithValue = true); save("create", "Create") }
                .contains("a new form has no values"),
        )
        // A task that saves nothing may show only such traits, and one collecting its form's type's has those to save.
        def(WfEntry.normal) { trait("score", onlyWithValue = true) }
        def { trait("score", onlyWithValue = true); ftypeTraits = true; save("save", "Save", WfSaveKind.edit) }
    }

    @Test
    fun anApprovalByDefaultShowsTheStepThatCollects() {
        val review = parseWfDef(
            cxt,
            WfDefBuilder("review", WfEntry.normal).apply {
                task("apply", "Apply") { trait("budget"); save("save", "Save", WfSaveKind.edit) }
                task("seen", "Seen") { trait("score", onlyWithValue = true) }
                task("accept", "Accept") { approval("reviewed", "Accept it?", "Accept") }
            }.build(),
        )
        // The step only showing the score collects nothing, so the approval shows the one before it.
        assertEquals(listOf("apply"), review.approvalShows(review.task("accept")!!))
        assertEquals(listOf("budget"), review.approvalShownTraits(review.task("accept")!!))
    }

    @Test
    fun anOverlayMergingItInLeavesTheTraitOptional() {
        val base = mapOf(WFD.id to "all", WFD.traits to listOf(WfTraitRef("score").toJsonMap()))
        fun merged(entry: Map<String, Any?>) = mergeOverlay(
            workflowTaskMergeSpec, base, mapOf(WFD.merge to mapOf(WFD.traits to MCH.merge), WFD.traits to listOf(entry)),
        ).value[WFD.traits].toJsonListOfMaps().single().let { WfTraitRef.of(it) }
        val shown = merged(mapOf(WFD.traitId to "score", WFD.onlyWithValue to true))
        assertEquals(false to true, shown.required to shown.onlyWithValue)
        // What the overlay does say stands, refused or not.
        val stated = merged(mapOf(WFD.traitId to "score", WFD.onlyWithValue to true, WFD.required to true))
        assertEquals(true to true, stated.required to stated.onlyWithValue)
        assertEquals(true, merged(mapOf(WFD.traitId to "score", WFD.onlyWithValue to false)).required)
    }

    @Test
    fun aLockAndASaveRuleGoByWhatTheTaskSaves() {
        fun review(lockScore: Boolean, onlyShown: Boolean) = WfDefBuilder("review", WfEntry.normal).apply {
            task("record", "Record") {
                trait("notes")
                trait("score", required = false, onlyWithValue = onlyShown)
                save("save", "Save", WfSaveKind.edit)
                saveWhen("reviewer")
            }
            lock("notes", writableVia = "record")
            if (lockScore) lock("score", writableVia = "record")
        }.build()
        // A trait the task saves wants a lock; one it only shows is not its to restrict.
        fun unlocked(onlyShown: Boolean) = parseWfDef(cxt, review(lockScore = false, onlyShown = onlyShown)).unlockedSaveRuleTraits()
        assertEquals(mapOf("record" to listOf("score")), unlocked(onlyShown = false))
        assertEquals(emptyMap(), unlocked(onlyShown = true))
        // Nor can a lock be written through it.
        val refused = assertFailsWith<KdrException> { parseWfDef(cxt, review(lockScore = true, onlyShown = true)) }
        assertTrue(refused.message.orEmpty().contains("which does not collect it"))
    }

    @Test
    fun aFormTypeListsItToo() {
        val type = FTypeDef("grant", "Grant", traits = listOf(WfTraitRef("ask"), WfTraitRef("score", onlyWithValue = true)))
        val read = FTypeDef.fromEntry(type.toEntry(), null, false)
        assertEquals(type.toEntry()[FTYPE.traits], read.toEntry()[FTYPE.traits])
        assertEquals(listOf(false, true), read.traits.map { it.onlyWithValue })

        fun collects(entry: WfEntry, own: WfTaskBuilder.() -> Unit = { trait("ftype") }) = def(entry) {
            own()
            ftypeTraits = true
            save("save", "Save", if (entry == WfEntry.creation) WfSaveKind.create else WfSaveKind.edit)
        }.forFtype(type).tasks.single()
        collects(WfEntry.coreDetails).let {
            assertEquals(listOf("ftype", "ask", "score"), it.traits.map { t -> t.traitId })
            assertEquals(listOf("ftype", "ask"), it.savedTraitIds)
        }
        // A new form has no values, so creation takes the rest, and an editor listing what a type brings says so.
        assertEquals(listOf("ftype", "ask"), collects(WfEntry.creation).traits.map { it.traitId })
        assertEquals(listOf("ask"), ftypeBrings(WfEntry.creation, emptyList(), emptySet(), type).map { it.traitId })
        assertEquals(listOf("ask", "score"), ftypeBrings(WfEntry.coreDetails, emptyList(), emptySet(), type).map { it.traitId })
        // What a function may give defaults for is what the task may save.
        val byType = def { trait("ftype"); ftypeTraits = true; save("save", "Save", WfSaveKind.edit) }
        assertEquals(listOf("ftype", "ask", "score"), byType.traitIdsOverFtypes(byType.tasks.single(), listOf(type)))
        assertEquals(listOf("ftype", "ask"), byType.traitIdsOverFtypes(byType.tasks.single(), listOf(type), savedOnly = true))
        assertEquals(listOf("name", "budget"), details.traitIdsOverFtypes(details.tasks.single(), listOf(type), savedOnly = true))
        // A task's own ordinary entry stands; and a type that requires a trait the task only shows has it collected there.
        assertEquals(listOf("score", "ask"), collects(WfEntry.coreDetails) { trait("score", required = false) }.savedTraitIds)
        collects(WfEntry.coreDetails) { trait("ftype"); trait("ask", onlyWithValue = true) }.let {
            assertEquals(listOf("ftype", "ask"), it.savedTraitIds)
            assertEquals(listOf("ftype", "ask"), it.requiredTraitIds)
        }
    }

    @Test
    fun aWorkflowMadeFromATemplateSetsItAndClearsIt() {
        val template = parseWfDef(
            cxt,
            WfDefBuilder("kdr:details", WfEntry.coreDetails).apply {
                task("all", "All") { trait("name"); save("save", "Save", WfSaveKind.edit) }
            }.build(),
        )
        fun slots(vararg refs: WfTraitRef) = WfTemplateSlots(null, "kdr:details", "Mine", listOf(WfTaskSlot("all", "All", refs.toList())))
        val both = slots(WfTraitRef("name"), WfTraitRef("score", onlyWithValue = true))
        // Over the wire and back, into a workflow, and out of it again.
        assertEquals(both.toInfo(), templateSlotsFromInfo(both.toInfo()).toInfo())
        assertEquals(emptyList(), templateSlotProblems(template, both))
        val made = withTemplateSlots(cxt, template, templateSlotsFromInfo(both.toInfo()), "details")
        assertEquals(listOf("name"), made.tasks.single().savedTraitIds)
        assertEquals(listOf(false, true), templateSlotsOf(made).tasks.single().traits.map { it.onlyWithValue })
        val cleared = withTemplateSlots(cxt, made, slots(WfTraitRef("name"), WfTraitRef("score", required = false)), "details")
        assertEquals(listOf("name", "score"), cleared.tasks.single().savedTraitIds)
        // What the definition refuses, the slots say first, by the step's name.
        val problems = templateSlotProblems(template, slots(WfTraitRef("score", onlyWithValue = true)))
        assertTrue(problems.single().startsWith("Task 'All' offers a save"))
        val creation = parseWfDef(
            cxt,
            WfDefBuilder("kdr:make", WfEntry.creation).apply { task("all", "All") { trait("name"); save("create", "Create") } }.build(),
        )
        val atCreation = WfTemplateSlots(null, "kdr:make", "Mine", both.tasks)
        assertTrue(templateSlotProblems(creation, atCreation).single().contains("a new form has no values"))
    }
}
