package com.dynamicruntime.common.schema

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.filekind.FileKinds
import com.dynamicruntime.common.table.DTAB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A table field declares its rows' type, whose properties are its columns (issue #1882). */
class SchDataTableParseTest {
    private val line: Map<String, Any?> = mapOf(
        SCH.type to SCT.kObject,
        SCH.properties to mapOf(
            "day" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date),
            "amount" to mapOf(SCH.type to SCT.number, SCH.minimum to 0),
        ),
        SCH.required to listOf("day", "amount"),
    )

    private fun table(vararg extra: Pair<String, Any?>): Map<String, Any?> =
        mapOf(SCH.type to SCT.string, SCH.format to SFMT.dataFile, SCH.fileKinds to listOf(FKIND.csv)) + extra

    private fun parse(field: Map<String, Any?>, rowType: Map<String, Any?> = line): Map<String, SchType> = parseSchemaTypes(
        mapOf(
            "ns.Line" to rowType,
            "ns.Claim" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("lines" to field)),
        ),
    )

    private fun field(field: Map<String, Any?>, rowType: Map<String, Any?> = line): SchType =
        parse(field, rowType).getValue("ns.Claim").properties.getValue("lines").valueType

    private fun refusal(field: Map<String, Any?>, rowType: Map<String, Any?> = line): String =
        assertFailsWith<KdrException> { parse(field, rowType) }.message.orEmpty()

    private fun rowsOf(rowType: Map<String, Any?>) = table(SCH.fileRows to rowType)

    private val byRef = table(SCH.fileRows to mapOf(SCH.dRef to "ns.Line"))

    @Test
    fun aTableFieldBindsItsRowTypeByReference() {
        val types = parse(byRef + (SCH.fileMaxRows to 200))
        val lines = types.getValue("ns.Claim").properties.getValue("lines").valueType
        assertTrue(lines.isDataTable())
        assertTrue(lines.isDataFile())
        assertSame(types.getValue("ns.Line"), lines.fileRowType)
        assertEquals(200, lines.tableRowLimit())
        assertEquals(listOf(FileKinds.csv), lines.fileKinds)
    }

    @Test
    fun aTableFieldTakesItsRowTypeInline() {
        val lines = field(rowsOf(line))
        assertEquals(listOf("day", "amount"), lines.fileRowType?.properties?.keys?.toList())
        assertEquals(DTAB.defaultMaxRows, lines.tableRowLimit())
    }

    /** [line] with a computed column [name] of [type], worked out by [script], and [extra] columns beside. */
    private fun withComputed(
        name: String,
        script: Any?,
        type: String = SCT.number,
        required: Boolean = false,
        extra: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> = line + mapOf(
        SCH.properties to line.getValue(SCH.properties) as Map<*, *> + extra + (name to mapOf(SCH.type to type, SCH.computed to script)),
        SCH.required to listOf("day", "amount") + listOfNotNull(name.takeIf { required }),
    )

    @Test
    fun aComputedColumnNamesTheRowsOtherColumns() {
        // Issue #1952: worked out from the row's columns, and kept on the column's type.
        val lines = field(rowsOf(withComputed("doubled", "amount * 2")))
        assertEquals("amount * 2", lines.fileRowType?.properties?.getValue("doubled")?.valueType?.computed)
        // A computed column may read another, in either order.
        val doubled = mapOf("doubled" to mapOf(SCH.type to SCT.number, SCH.computed to "amount * 2"))
        field(rowsOf(withComputed("tripled", "doubled + amount", extra = doubled)))
        // Not a column of the table, itself, or a cycle.
        assertTrue("'price', which is not a column" in refusal(rowsOf(withComputed("total", "price * 2"))))
        assertTrue("computed from itself" in refusal(rowsOf(withComputed("total", "total + 1"))))
        val cycle = withComputed("a", "b + 1", extra = mapOf("b" to mapOf(SCH.type to SCT.number, SCH.computed to "a + 1")))
        assertTrue("computed from each other" in refusal(rowsOf(cycle)))
        // Never required of a row, which nobody can type it into.
        assertTrue("is computed, and so cannot be required" in refusal(rowsOf(withComputed("total", "amount * 2", required = true))))
    }

    @Test
    fun aComputedColumnIsAnExpressionOverACell() {
        assertTrue("not an expression" in refusal(rowsOf(withComputed("total", "amount *"))))
        // Not text: refused by the keyword's shape, before the expression is read.
        assertTrue(SCH.computed in refusal(rowsOf(withComputed("total", 5))))
        assertTrue("pulls copy" in refusal(rowsOf(withComputed("total", "@t(\"x.y\")", type = SCT.string))))
        // A cell's kind of value, and not beside a keyword saying it comes from elsewhere.
        assertTrue("works out a cell" in refusal(rowsOf(withComputed("total", "amount", type = SCT.array))))
        val derived = line + mapOf(
            SCH.properties to line.getValue(SCH.properties) as Map<*, *> +
                ("total" to mapOf(SCH.type to SCT.number, SCH.computed to "amount", SCH.derived to true)),
        )
        assertTrue("both '${SCH.computed}' and '${SCH.derived}'" in refusal(rowsOf(derived)))
    }

    @Test
    fun aComputedKeywordWhereNoTableReadsItIsMisplaced() {
        // Issue #1952: a row type a table reads may compute; a form's own field may not, where it would do nothing.
        val types = parse(byRef, withComputed("doubled", "amount * 2"))
        assertTrue(misplacedComputedProblems(mapOf(null to types)).isEmpty())
        val own = parseSchemaTypes(
            mapOf(
                "ns.Report" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.properties to mapOf(
                        "count" to mapOf(SCH.type to SCT.integer),
                        "total" to mapOf(SCH.type to SCT.number, SCH.computed to "count * 2"),
                    ),
                ),
            ),
        )
        val problems = misplacedComputedProblems(mapOf(null to own))
        assertEquals(1, problems.size)
        assertTrue(problems.single().startsWith("Type 'ns.Report': property 'total' has '${SCH.computed}'"), problems.single())
        assertTrue("'computeValue'" in problems.single())
        // A row type declared in one store and read by a table in another -- bound to it, as a client's table is to a
        // global row type -- is a row type.
        val rowOnly = parseSchemaTypes(mapOf("ns.Line" to withComputed("doubled", "amount * 2")))
        assertEquals(1, misplacedComputedProblems(mapOf(null to rowOnly)).size)
        val clientTable = parseSchemaTypes(
            mapOf("ns.Claim" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("lines" to byRef))),
            existingTypes = rowOnly,
        )
        assertTrue(misplacedComputedProblems(mapOf(null to rowOnly, "acme" to clientTable)).isEmpty())
    }

    @Test
    fun aFileFieldThatIsNoTableIsNotOne() {
        val photo = field(table(SCH.fileKinds to listOf(FKIND.png)))
        assertTrue(!photo.isDataTable())
        assertNull(photo.fileRowType)
    }

    @Test
    fun csvAndRowsComeTogether() {
        assertTrue("declares no '${SCH.fileRows}'" in refusal(table()))
        assertTrue("beside other kinds" in refusal(byRef + (SCH.fileKinds to listOf(FKIND.csv, FKIND.pdf))))
        assertTrue("must hold only 'csv'" in refusal(byRef + (SCH.fileKinds to listOf(FKIND.pdf))))
        assertTrue("'${SCH.fileMaxRows}'" in refusal(table(SCH.fileKinds to listOf(FKIND.pdf), SCH.fileMaxRows to 5)))
        // Off a file field, either keyword constrains nothing.
        val text = mapOf(SCH.type to SCT.string, SCH.fileRows to mapOf(SCH.dRef to "ns.Line"))
        assertTrue("'${SCH.fileRows}'" in refusal(text))
    }

    @Test
    fun theMostRowsIsAWholeNumberWithinTheCodecsLimit() {
        assertEquals(5000, field(byRef + (SCH.fileMaxRows to 5000)).tableRowLimit())
        for (bad in listOf(0, 5001, 10.5, "many")) {
            assertTrue("whole number of rows" in refusal(byRef + (SCH.fileMaxRows to bad)), "$bad")
        }
    }

    @Test
    fun aRowTypeMustBeAnObjectOfColumns() {
        assertTrue("an object" in refusal(rowsOf(mapOf(SCH.type to SCT.string))))
        assertTrue("declares no columns" in refusal(rowsOf(mapOf(SCH.type to SCT.kObject))))
        assertTrue("undeclared" in refusal(rowsOf(line + (SCH.additionalProperties to true))))
        assertTrue("unknown type" in refusal(table(SCH.fileRows to mapOf(SCH.dRef to "ns.Nothing"))))
        val wide = mapOf(SCH.type to SCT.kObject, SCH.properties to (1..101).associate { "c$it" to mapOf(SCH.type to SCT.string) })
        assertTrue("at most 100" in refusal(rowsOf(wide)))
    }

    @Test
    fun aColumnIsAValueACellCarries() {
        fun column(body: Map<String, Any?>, name: String = "c") = refusal(rowsOf(mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf(name to body))))
        // A list is a column only of text choices (issue #2011), never computed, no choice's value holding a ';'.
        fun listColumn(items: Map<String, Any?>) = mapOf(SCH.type to SCT.array, SCH.items to items)
        assertTrue("is a list of something other than text choices" in column(listColumn(mapOf(SCH.type to SCT.string))))
        assertTrue("is a list of something other than text choices" in column(listColumn(mapOf(SCH.type to SCT.number))))
        assertTrue("not a string, number, integer, boolean, or list of choices" in column(mapOf(SCH.type to SCT.kObject)))
        val withSemicolon = listOf(mapOf(SCH.value to "a;b", SCH.label to "A and B"))
        assertTrue("holds the ';'" in column(listColumn(mapOf(SCH.type to SCT.string, SCH.options to withSemicolon))))
        assertTrue("is a file" in column(table(SCH.fileKinds to listOf(FKIND.png))))
        assertTrue("is derived" in column(mapOf(SCH.type to SCT.number, SCH.derived to true)))
        assertTrue("is a secret" in column(mapOf(SCH.type to SCT.string, SCH.sensitive to true)))
        assertTrue("shown only by a fact" in column(mapOf(SCH.type to SCT.string, SCH.visibleWhen to "isAdmin")))
        assertTrue("spaces around its name" in column(mapOf(SCH.type to SCT.string), name = "amount "))
        // Choices, booleans, integers, days, and moments (issue #1958) are columns.
        val fine = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf(
                "kind" to mapOf(SCH.type to SCT.string, SCH.options to listOf(mapOf(SCH.value to "meal", SCH.label to "Meal"))),
                "receipt" to mapOf(SCH.type to SCT.boolean),
                "count" to mapOf(SCH.type to SCT.integer),
                "on" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.date),
                "at" to mapOf(SCH.type to SCT.string, SCH.format to SFMT.dateTime),
            ),
        )
        assertEquals(5, field(rowsOf(fine)).fileRowType?.properties?.size)
    }

    @Test
    fun aColumnMayHoldSeveralChoicesToACell() {
        // Issue #2011: a list of text choices, closed, open, or sourced.
        val tags = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf(
                "tags" to mapOf(
                    SCH.type to SCT.array,
                    SCH.items to mapOf(SCH.type to SCT.string, SCH.options to listOf(mapOf(SCH.value to "meal", SCH.label to "Meal"))),
                ),
                "vendors" to mapOf(
                    SCH.type to SCT.array,
                    SCH.items to mapOf(
                        SCH.type to SCT.string, SCH.openOptions to true,
                        SCH.options to listOf(mapOf(SCH.value to "acme", SCH.label to "Acme")),
                    ),
                ),
                "formTypes" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string, SCH.optionsSource to "kdr:ftypes")),
            ),
        )
        val rows = field(rowsOf(tags)).fileRowType!!
        assertEquals(listOf("tags", "vendors", "formTypes"), rows.properties.keys.toList())
    }

    @Test
    fun aChoiceColumnsListMayBeClosedOpenOrSourced() {
        // Issue #1965: suggestions a cell may stray from (g-openOptions), and a list filled in when the schema is served
        // (g-optionsSource, a field keyword, which a column is), as a form's field may have.
        val choices = mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf(
                "kind" to mapOf(SCH.type to SCT.string, SCH.options to listOf(mapOf(SCH.value to "meal", SCH.label to "Meal"))),
                "vendor" to mapOf(
                    SCH.type to SCT.string, SCH.openOptions to true,
                    SCH.options to listOf(mapOf(SCH.value to "acme", SCH.label to "Acme")),
                ),
                "formType" to mapOf(SCH.type to SCT.string, SCH.optionsSource to "kdr:ftypes"),
            ),
        )
        val rows = field(rowsOf(choices)).fileRowType!!
        assertEquals(listOf("kind", "vendor", "formType"), rows.properties.keys.toList())
        assertTrue(rows.properties.getValue("vendor").valueType.openOptions)
        assertEquals("kdr:ftypes", rows.properties.getValue("formType").valueType.optionsSource)
    }

    @Test
    fun aColumnMayBeAReferenceToASharedScalar() {
        val types = parseSchemaTypes(
            mapOf(
                "ns.Category" to mapOf(SCH.type to SCT.string, SCH.options to listOf(mapOf(SCH.value to "meal"))),
                "ns.Line" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("category" to mapOf(SCH.dRef to "ns.Category"))),
                "ns.Claim" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf("lines" to byRef)),
            ),
        )
        assertTrue(types.getValue("ns.Claim").properties.getValue("lines").valueType.isDataTable())
    }
}
