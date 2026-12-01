package com.dynamicruntime.common.schema

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.Parsed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Layouts and narrowing as reports (issue #909): each problem is coded and located within the block or type it is
 * in, with the sentence the boot has always printed. In `commonTest`, so backend and browser agree.
 */
class SchLayoutReportTest {
    private val where = "Type 't.A'"

    private fun failed(raw: Map<String, Any?>) = assertIs<Parsed.Failed>(parseSchLayoutResult(where, raw)).problems

    /** An object type `t.A` with [props], parsed. */
    private fun objType(vararg props: Pair<String, Map<String, Any?>>) =
        parseSchemaTypes(mapOf("t.A" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf(*props))))
            .getValue("t.A")

    private fun layoutOf(vararg fields: Map<String, Any?>) =
        parseSchLayout(where, mapOf(SL.schemaFields to fields.toList()))

    @Test
    fun aLayoutBlockReportsEveryProblemAtItsPlace() {
        val raw = mapOf(
            SL.schemaFields to listOf(
                mapOf(SL.field to "a", "lable" to "A"),
                mapOf(SL.label to "no field"),
                mapOf(SL.field to "c", SL.defaultMode to "sideways"),
            ),
            SL.strings to mapOf(LAYSTR.formErrorHint to 5),
            SL.mode to "loose",
        )
        val problems = failed(raw)
        assertEquals(
            listOf(
                LayoutError.unknownKey, LayoutError.noFieldName, LayoutError.badValue, LayoutError.badValue,
                LayoutError.badValue,
            ),
            problems.map { it.code },
        )
        assertEquals(
            listOf(
                "schemaFields[0]", "schemaFields[1]", "schemaFields[2].defaultMode",
                "strings.${LAYSTR.formErrorHint}", "mode",
            ),
            problems.map { it.location?.path },
        )
        // The throwing form raises the first, word for word.
        val thrown = assertFailsWith<KdrException> { parseSchLayout(where, raw) }
        assertEquals(problems.first().message, thrown.message)
    }

    @Test
    fun aNestedLayoutIsLocatedWhereItSits() {
        val body = mapOf(SCH.properties to mapOf("inner" to mapOf(SCH.layout to mapOf<String, Any?>())))
        val problem = assertIs<Parsed.Failed>(parseTypeLayout("t.A", body)).problems.single()
        assertEquals(LayoutError.nestedLayout, problem.code)
        assertEquals("properties.inner", problem.location?.path)
    }

    @Test
    fun aTemplateFaultCarriesItsFieldAndItsOffset() {
        val type = objType("n" to mapOf(SCH.type to SCT.integer))
        val layout = layoutOf(mapOf(SL.field to "n", SL.hint to $$"at most ${max}"))
        val problem = layoutTemplateProblems(where, layout, type).single()
        assertEquals(LayoutError.unknownParam, problem.code)
        assertEquals("schemaFields[0].hint", problem.location?.path)

        val broken = layoutOf(mapOf(SL.field to "n", SL.label to $$"Count ${n"))
        val malformed = layoutTemplateProblems(where, broken, type).single()
        assertEquals(LayoutError.malformedTemplate, malformed.code)
        assertEquals("schemaFields[0].label", malformed.location?.path)
        assertEquals(6, malformed.location?.offset)
    }

    @Test
    fun aReadDescriptionIsCopyForWhoeverReadsTheField() {
        // Issue #1876: a description for a form being read, beside the one for entering the value; copy like the rest.
        val type = objType("occurredAt" to mapOf(SCH.type to SCT.string))
        val good = layoutOf(
            mapOf(SL.field to "occurredAt", SL.description to "Your best guess.", SL.readDescription to "Their best guess."),
        )
        val field = good.fields.single()
        assertEquals("Their best guess.", field.readDescription)
        assertEquals("Their best guess.", field.toJsonMap()[SL.readDescription])
        assertEquals("Their best guess.", field.copyIn(SL.readDescription))
        assertEquals("Your best guess.", field.copyIn(SL.description))
        assertEquals(emptyList(), layoutFieldProblems(where, good, type) + layoutTemplateProblems(where, good, type))
        // A malformed template is caught in it as in any copy.
        val bad = layoutOf(mapOf(SL.field to "occurredAt", SL.readDescription to $$"Given ${"))
        assertEquals(
            listOf("schemaFields[0].readDescription"),
            layoutTemplateProblems(where, bad, type).map { it.location?.path },
        )
    }

    @Test
    fun anEntryLabelHeadsAListOfEntriesAndIsGivenOnlyItsNumber() {
        // Issue #1714: what a form heads each entry of a list with, a template over the entry's number.
        val type = objType(
            "speakers" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.kObject)),
            "topics" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string, SCH.options to listOf("a", "b"))),
            "title" to mapOf(SCH.type to SCT.string),
        )
        val good = layoutOf(mapOf(SL.field to "speakers", SL.entryLabel to $$"Co-speaker ${n}"))
        assertEquals($$"Co-speaker ${n}", good.fields.single().entryLabel)
        assertEquals($$"Co-speaker ${n}", good.fields.single().toJsonMap()[SL.entryLabel])
        // Read by its slot's name, as Design View reads a field's copy (issue #1748); a name that is no copy reads nothing.
        assertEquals($$"Co-speaker ${n}", good.fields.single().copyIn(SL.entryLabel))
        assertEquals(null, good.fields.single().copyIn(SL.hint))
        assertEquals(null, good.fields.single().copyIn(SL.required))
        assertEquals(emptyList(), layoutFieldProblems(where, good, type) + layoutTemplateProblems(where, good, type))

        // Only a list drawn entry by entry: neither a plain field nor a list of choices, which is one control.
        val notLists = layoutOf(
            mapOf(SL.field to "title", SL.entryLabel to "Line"),
            mapOf(SL.field to "topics", SL.entryLabel to "Topic"),
        )
        val misplaced = layoutFieldProblems(where, notLists, type)
        assertEquals(listOf(LayoutError.entryLabelNotList, LayoutError.entryLabelNotList), misplaced.map { it.code })
        assertEquals(listOf("schemaFields[0].entryLabel", "schemaFields[1].entryLabel"), misplaced.map { it.location?.path })

        // Given its number alone: anything else would render as written.
        val otherParam = layoutOf(mapOf(SL.field to "speakers", SL.entryLabel to $$"Speaker ${name}"))
        val problem = layoutTemplateProblems(where, otherParam, type).single()
        assertEquals(LayoutError.unknownParam, problem.code)
        assertEquals("schemaFields[0].entryLabel", problem.location?.path)
    }

    @Test
    fun aListIsAGridOnlyWhereItsLayoutAsksAndAGridCanEditIt() {
        // Issue #1953: a list of objects with plain fields is drawn as a grid when its layout says `listAs: grid`.
        val line = mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("item" to mapOf(SCH.type to SCT.string)))
        val nested = mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("where" to line))
        val type = objType(
            "lines" to mapOf(SCH.type to SCT.array, SCH.items to line),
            "visits" to mapOf(SCH.type to SCT.array, SCH.items to nested),
            "topics" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string, SCH.options to listOf("a", "b"))),
            "title" to mapOf(SCH.type to SCT.string),
        )
        val good = layoutOf(mapOf(SL.field to "lines", SL.listAs to SLLA.grid), mapOf(SL.field to "visits", SL.listAs to SLLA.entries))
        assertEquals(listOf(true, false), good.fields.map { it.asGrid })
        assertEquals(SLLA.grid, good.fields.first().toJsonMap()[SL.listAs])
        assertEquals(emptyList(), layoutFieldProblems(where, good, type))
        // Nothing said is entries: a list never becomes a grid on its own.
        assertEquals(false, layoutOf(mapOf(SL.field to "lines", SL.label to "Lines")).fields.single().asGrid)

        // A value outside the set is refused at the parse.
        val badValue = failed(mapOf(SL.schemaFields to listOf(mapOf(SL.field to "lines", SL.listAs to "table")))).single()
        assertEquals(LayoutError.badValue, badValue.code)
        assertEquals("schemaFields[0].listAs", badValue.location?.path)

        // A grid only where one can edit the list, and `entries` only on a list of entries.
        val unfit = layoutOf(
            mapOf(SL.field to "visits", SL.listAs to SLLA.grid),
            mapOf(SL.field to "topics", SL.listAs to SLLA.grid),
            mapOf(SL.field to "title", SL.listAs to SLLA.entries),
        )
        val unfitProblems = layoutFieldProblems(where, unfit, type)
        assertEquals(List(3) { LayoutError.listAsNotFit }, unfitProblems.map { it.code })
        assertEquals((0..2).map { "schemaFields[$it].listAs" }, unfitProblems.map { it.location?.path })
        assertTrue("column 'where'" in unfitProblems.first().message, unfitProblems.first().message)

        // A grid heads no entries, so it takes no entryLabel.
        val headed = layoutOf(mapOf(SL.field to "lines", SL.listAs to SLLA.grid, SL.entryLabel to $$"Line ${n}"))
        assertEquals(listOf(LayoutError.entryLabelOnGrid), layoutFieldProblems(where, headed, type).map { it.code })
    }

    @Test
    fun aFieldTheTypeLacksIsLocatedAtItsEntry() {
        val layout = layoutOf(mapOf(SL.field to "a"), mapOf(SL.field to "b"))
        val problem = layoutFieldProblems(where, layout, objType("a" to emptyMap())).single()
        assertEquals(LayoutError.undeclaredField, problem.code)
        assertEquals("schemaFields[1].field", problem.location?.path)
    }

    @Test
    fun aWideningIsCodedAndLocatedAtTheKeywordInTheType() {
        val base = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf("kind" to mapOf(SCH.type to SCT.string, SCH.options to listOf("a", "b"))),
            SCH.required to listOf("kind"),
        )
        val kind = mapOf(SCH.type to SCT.string, SCH.options to listOf("a", "c"))
        val overlay = mapOf(SCH.properties to mapOf("kind" to kind))
        val problem = narrowingProblems("t.A", base, overlay).single()
        assertEquals(NarrowingError.addsChoice, problem.code)
        assertEquals("t.A.properties.kind.${SCH.options}", problem.location?.path)
        assertTrue("'t.A.kind'" in problem.message)
    }
}
