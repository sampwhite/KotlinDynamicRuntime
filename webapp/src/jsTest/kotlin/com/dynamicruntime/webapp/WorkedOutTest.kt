package com.dynamicruntime.webapp

import com.dynamicruntime.common.datafile.STF
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.schema.CVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SFU
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.util.toJsonListOfMaps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A form that works its computed values out as it is filled in (issue #2126): pure, under Node. */
class WorkedOutTest {
    private fun computed(target: String, script: String) = mapOf(SFU.fn to CVF.fn, CVF.target to target, CVF.script to script, SFU.inPage to true)

    private fun whenLarge(vararg fields: String) = mapOf(
        SCH.kIf to mapOf(SCH.required to listOf("large"), SCH.properties to mapOf("large" to mapOf(SCH.const to true))),
        SCH.kThen to mapOf(SCH.required to fields.toList()),
        SCH.kElse to mapOf(SCH.not to mapOf(SCH.required to fields.toList())),
    )

    private val text = mapOf(SCH.type to SCT.string)
    private val number = mapOf(SCH.type to SCT.number)
    private val large = mapOf(SCH.type to SCT.boolean, SCH.derived to true)

    private fun entry(traitId: String, action: Boolean) = mapOf(
        SCH.type to SCT.kObject,
        SCH.properties to buildMap {
            put(GE.traitId, mapOf(SCH.type to SCT.string, SCH.const to traitId))
            if (action) put(GED.action, text)
            put(GE.data, mapOf(SCH.dRef to "t.$traitId") + if (action) mapOf(SCH.optionalContents to true) else emptyMap())
        },
    )

    private fun union(action: Boolean): Map<String, Any?> = mapOf(
        SCH.type to SCT.array,
        SCH.items to mapOf(
            SCH.oneOf to listOf("spend", "job").map { mapOf(SCH.dRef to "t.$it.${if (action) "edit" else "entry"}") },
            SCH.discriminator to mapOf(SCH.propertyName to GE.traitId),
        ),
    )

    private val types = parseSchemaTypes(
        mapOf(
            "t.spend" to mapOf(
                SCH.type to SCT.kObject, SCH.required to listOf("amount"),
                SCH.properties to mapOf(
                    "amount" to number, "large" to large, "why" to text, "reviewer" to text + (SCH.default to "Finance"),
                ),
                SCH.onWrite to listOf(computed("large", "amount > 100")),
            ) + whenLarge("why", "reviewer"),
            "t.job" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf("amount" to number, "large" to large, "permitNo" to text + (SCH.counter to "permit")),
                SCH.onWrite to listOf(computed("large", "amount > 100")),
            ) + whenLarge("permitNo"),
            "t.gated" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf("amount" to number + (SCH.visibleWhen to "kdr:hasAdminLevel"), "large" to large, "why" to text),
                SCH.onWrite to listOf(computed("large", "amount > 100")),
            ) + whenLarge("why"),
            "t.spend.entry" to entry("spend", action = false), "t.job.entry" to entry("job", action = false),
            "t.spend.edit" to entry("spend", action = true), "t.job.edit" to entry("job", action = true),
            "t.create" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf(GDF.entries to union(action = false))),
            "t.target" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf(GPF.edits to union(action = true))),
        ),
    )
    private val spend = types.getValue("t.spend")
    private val create = types.getValue("t.create")
    private val target = types.getValue("t.target")

    /** A workflow's section, whose root is a trait's data. */
    private val section = FormOpts(friendly = true, derivedRootIsTraitData = true)

    private fun drawn(type: SchType, values: Map<String, Any?>, opts: FormOpts = section): List<String> =
        editedFieldPlan(type, values, opts.workingOn(type, values)).filter { it.hidden == null }.map { it.name }

    private fun check(type: SchType, values: Map<String, Any?>, opts: FormOpts = section): InputCheck =
        checkInput(type, values, workedOut = opts.workingOn(type, values).workedOut)

    @Test
    fun aFieldComesAndGoesAsTheAnswerIsRetyped() {
        val asked = listOf("amount", "large", "why", "reviewer")
        val reason = "A second press."
        // 500 retyped as 600 passes through nothing, 6, and 60.
        for ((typed, fields) in listOf(
            "500" to asked, "50" to asked.take(2), "5" to asked.take(2), "" to asked.take(2), "6" to asked.take(2), "60" to asked.take(2),
            "600" to asked,
        )) {
            val values = mapOf("amount" to typed, "why" to reason)
            assertEquals(fields, drawn(spend, values), typed)
            // The text is the form's throughout, and is sent only while its field is on the form.
            assertEquals(reason, values["why"])
            if (typed.isNotEmpty()) assertEquals(reason.takeIf { fields == asked }, check(spend, values).payload!!["why"], typed)
        }
    }

    @Test
    fun aFieldTheAnswerAsksForIsRequired() {
        assertEquals(listOf("why"), check(spend, mapOf("amount" to "500", "reviewer" to "Dana")).failures.map { it.path })
        assertTrue(check(spend, mapOf("amount" to "50")).isValid)
        // The reviewer takes its default, as the save gives it.
        assertEquals("Finance", check(spend, mapOf("amount" to "500", "why" to "y")).payload!!["reviewer"])
    }

    /** What the page sends has no value of its own in it: the save works each out again. */
    @Test
    fun aValueWorkedOutIsShownAndNeverSent() {
        val values = mapOf("amount" to "500", "why" to "y", "large" to false)
        val plan = editedFieldPlan(spend, values, section.workingOn(spend, values)).single { it.name == "large" }
        assertEquals<Any?>(true, plan.workedOut?.shown("large"))
        assertFalse("large" in check(spend, values).payload!!)
    }

    @Test
    fun aCreateAndAnEditDoTheSameForEachEntry() {
        fun entry(amount: Any?, more: Map<String, Any?> = emptyMap()) = mapOf(GE.traitId to "spend", GE.data to mapOf("amount" to amount) + more)
        val why = mapOf("why" to "y")
        val whole = mapOf(GED.action to GedraEditAction.addOrReplace.name)
        val form = FormOpts(friendly = true)
        for ((type, list, more) in listOf(Triple(create, GDF.entries, emptyMap()), Triple(target, GPF.edits, whole))) {
            val values = mapOf(list to listOf(entry("50", why) + more, entry("500", why) + more, entry("500") + more))
            val opts = form.workingOn(type, values)
            val paths = List(3) { "$list[$it].${GE.data}" }
            assertEquals(paths.toSet(), opts.workedOut.keys)
            assertEquals(listOf<Boolean?>(false, true, true), paths.map { opts.workedOut.getValue(it).values.holds })
            val sent = withoutRuledOut(values, opts.workedOut)[list].toJsonListOfMaps().map { (it[GE.data] as Map<*, *>)["why"] }
            assertEquals(listOf(null, "y", null), sent)
            // An edit's data may be a fragment, so what it lacks is said by the edit's own check.
            val failures = checkInput(type, values, workedOut = opts.workedOut).failures +
                if (type === target) editDataCompletenessFailures(type, values, opts.workedOut) else emptyList()
            assertEquals(listOf("${paths[2]}.why"), failures.map { it.path }.filter { it.endsWith("why") }.distinct())
        }
    }

    /** An edit that merges into what is stored is worked out by the save alone, which has the rest of the data. */
    @Test
    fun aMergeIsLeftToTheSave() {
        val merge = mapOf(GE.traitId to "spend", GED.action to GedraEditAction.addOrMerge.name, GE.data to mapOf("why" to "y"))
        assertTrue(FormOpts(friendly = true).workingOn(target, mapOf(GPF.edits to listOf(merge))).workedOut.isEmpty())
        // As is every form of the catalog's, which documents the wire.
        assertTrue(FormOpts(derivedRootIsTraitData = true).workingOn(spend, mapOf("amount" to 5)).workedOut.isEmpty())
    }

    /** An input this viewer is not shown is not known here, so its value is not: the field is offered, and the save says. */
    @Test
    fun anInputTheViewerIsNotShownLeavesTheFieldToTheSave() {
        val gated = types.getValue("t.gated")
        val values = mapOf("why" to "y")
        val hidden = section.copy(gateAllows = { false })
        assertEquals(listOf("why"), drawn(gated, values, hidden))
        assertNull(hidden.workingOn(gated, values).workedOut.getValue("").ruledOut)
        assertEquals("y", check(gated, values, hidden).payload!!["why"])
        assertEquals(listOf("amount", "large"), drawn(gated, values))
    }

    /** A counter is asked for its number once the answer brings its field about, and not before (issue #2126). */
    @Test
    fun aCountersNumberIsAskedForOnceTheFieldBelongs() {
        val job = types.getValue("t.job")
        fun asked(amount: Any?, number: String? = null): Boolean {
            val values = mapOf("amount" to amount, "permitNo" to number)
            return wantsId(job, values, "permitNo", section.workingOn(job, values))
        }
        assertEquals(listOf(false, true, false), listOf(asked("50"), asked("500"), asked("500", "PM-1")))
        val entries = listOf("50", "500").map { mapOf(GE.traitId to "job", GE.data to mapOf("amount" to it)) }
        val opts = FormOpts(friendly = true).workingOn(create, mapOf(GDF.entries to entries))
        val slot = counterSlotsInEntries(entries, opts) { job }.single()
        val filled = withCounterId(entries, slot, "PM-1") { i, data ->
            wantsId(job, data, "permitNo", opts.rootedAt("${GDF.entries}[$i].${GE.data}"))
        }
        assertEquals(listOf(null, "PM-1"), filled.map { (it[GE.data] as Map<*, *>)["permitNo"] })
    }

    /** After a save the form holds what is stored, and the text it was keeping out of sight. */
    @Test
    fun aSaveLeavesTheHiddenTextWithTheForm() {
        val values = mapOf("amount" to "50", "why" to "y")
        val worked = section.workingOn(spend, values).workedOut
        assertEquals(mapOf<String, Any?>("amount" to 50, "large" to false, "why" to "y"),
            keepingRuledOut(mapOf("amount" to 50, "large" to false), values, worked))
        fun edits(traitId: String, data: Map<String, Any?>) =
            mapOf(GPF.edits to listOf(mapOf(GE.traitId to traitId, GED.action to GedraEditAction.addOrReplace.name, GE.data to data)))
        val held = edits("spend", values)
        val inEdits = FormOpts(friendly = true).workingOn(target, held).workedOut
        assertEquals(edits("spend", values + ("amount" to 50)), keepingRuledOut(edits("spend", mapOf("amount" to 50)), held, inEdits))
        // Not in another trait's entry that has taken its place.
        val other = edits("job", mapOf("amount" to 50))
        assertEquals(other, keepingRuledOut(other, held, inEdits))
    }

    /** The entry is found by its trait and key: a section taken out of the save is listed again after it, and moves the rest. */
    @Test
    fun theHiddenTextFollowsItsEntry() {
        val keyed = parseSchemaTypes(
            mapOf(
                "t.trip" to mapOf(
                    SCH.type to SCT.kObject, SCH.primaryKey to listOf("year"), SCH.required to listOf("year"),
                    SCH.properties to mapOf("year" to mapOf(SCH.type to SCT.integer), "amount" to number, "large" to large, "why" to text),
                    SCH.onWrite to listOf(computed("large", "amount > 100")),
                ) + whenLarge("why"),
                "t.trip.edit" to entry("trip", action = true),
                "t.target" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        GPF.edits to mapOf(
                            SCH.type to SCT.array,
                            SCH.items to mapOf(
                                SCH.oneOf to listOf(mapOf(SCH.dRef to "t.trip.edit")),
                                SCH.discriminator to mapOf(SCH.propertyName to GE.traitId),
                            ),
                        ),
                    ),
                ),
            ),
        ).getValue("t.target")
        fun edits(traitId: String, vararg data: Map<String, Any?>) = data.map {
            mapOf(GE.traitId to traitId, GED.action to GedraEditAction.addOrReplace.name, GE.data to it)
        }
        fun kept(type: SchType, fresh: List<Map<String, Any?>>, held: List<Map<String, Any?>>): List<Any?> {
            val values = mapOf(GPF.edits to held)
            val back = keepingRuledOut(mapOf(GPF.edits to fresh), values, FormOpts(friendly = true).workingOn(type, values).workedOut)
            return back[GPF.edits].toJsonListOfMaps().map { (it[GE.data] as Map<*, *>)["why"] }
        }
        val job = edits("job", mapOf("amount" to 5))
        val spent = edits("spend", mapOf("amount" to 50))
        assertEquals(listOf(null, "y"), kept(target, job + spent, edits("spend", mapOf("amount" to "50", "why" to "y"))))
        // Of the trait's entries, the one of the same key, typed as text and stored as a number.
        fun trip(year: Any, amount: Any, why: String? = null) =
            mapOf("year" to year, "amount" to amount) + listOfNotNull(why?.let { "why" to it })
        val stored = edits("trip", trip(2024L, 5L), trip(2025L, 6L), trip(2026L, 7L))
        assertEquals(listOf(null, "b", "c"), kept(keyed, stored, edits("trip", trip("2026", "7", "c"), trip("2025", "6", "b"))))
        // One that is gone has nowhere to go.
        assertEquals(listOf(null), kept(keyed, stored.take(1), edits("trip", trip("2026", "7", "c"))))
    }

    /**
     * Issue #2139's rule, over a computed condition: missing in what is stored already, and in a field the form does not draw,
     * it is no reason to stop the save. The stored data is judged by its own computed value, as the save judges it.
     */
    @Test
    fun anOldProblemAComputedValueDecidesIsLeftToTheSave() {
        fun left(values: Map<String, Any?>, stored: Map<String, Any?>, vararg drawn: String) =
            withoutUnseen(check(spend, values), spend, stored) { it.path in drawn }.failures.map { it.path }
        val old = mapOf("amount" to 500, "large" to true, "reviewer" to "Dana")
        assertEquals(emptyList(), left(old + ("reviewer" to "Kim"), old, "amount", "reviewer"))
        // Drawn, it can be put right.
        assertEquals(listOf("why"), left(old, old, "amount", "reviewer", "why"))
        // And this edit's own, whether the answer changed or the stored value was worked out by an older rule.
        assertEquals(listOf("why"), left(old, mapOf("amount" to 50, "large" to false), "amount"))
        assertEquals(listOf("why"), left(old, old + ("large" to false), "amount"))
    }

    /** A table's rows are its grid's: until it has read its file, what follows from them is not known. */
    @Test
    fun aTablesRowsAreItsGrids() {
        val claim = parseSchemaTypes(
            mapOf(
                "t.line" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("cost" to number)),
                "t.claim" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "lines" to mapOf(
                            SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf("csv"),
                            SCH.fileRows to mapOf(SCH.dRef to "t.line"),
                        ),
                        "total" to number + (SCH.derived to true), "large" to large, "why" to text,
                    ),
                    SCH.onWrite to listOf(
                        mapOf(
                            SFU.fn to STF.fn, STF.target to "total", STF.table to "lines", STF.column to "cost", STF.combine to "sum",
                            SFU.inPage to true,
                        ),
                        computed("large", "total > 100"),
                    ),
                ) + whenLarge("why"),
            ),
        ).getValue("t.claim")
        val stored = mapOf("lines" to "gd.df.c.1")
        val drafts = TableDrafts()
        fun holds(values: Map<String, Any?>) =
            section.workingOn(claim, values, FormTables(drafts, "claim")).workedOut.getValue("").values.holds
        assertNull(holds(stored))
        assertEquals(false, holds(emptyMap()))
        var cost = 60L
        val draft = TableDraft({ false }, { TableFlush.Unchanged }, {}, { listOf(mapOf("cost" to 50L), mapOf("cost" to cost)) })
        drafts.register(TableDraftKey("claim", "lines"), draft)
        assertEquals(true, holds(stored))
        cost = 5L
        assertEquals(false, holds(stored))
        assertEquals(listOf("lines"), decidingTables(claim, stored, section))
        // The grid gone with nothing unsaved, as when another task is drawn, its rows still count for the file they are of.
        val key = TableDraftKey("claim", "lines")
        drafts.leave(key, "gd.df.c.1", draft.rows()!!)
        drafts.unregister(key)
        assertEquals(false, holds(stored))
        assertNull(holds(mapOf("lines" to "gd.df.c.2")))
        // So what the form kept out of sight is still no unsaved change.
        val held = stored + ("why" to "y")
        assertEquals(stored, withoutRuledOut(held, section.workingOn(claim, held, FormTables(drafts, "claim")).workedOut))
        // Drawn again, it is its own once more, and what it left stands in until it has read its file.
        drafts.register(key, TableDraft({ false }, { TableFlush.Unchanged }, {}, { null }))
        assertEquals(false, holds(stored))
    }
}
