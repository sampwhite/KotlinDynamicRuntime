package com.dynamicruntime.kdn

import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The walk-through's page as its tests read it ([WalkThrough]): what the reader enters, by the marker on the line before
 * each piece, and that piece entered through the endpoints the pages use. Test support kept in main, as [TestUser] is,
 * since two modules' tests follow the page: `PublicWalkThroughTest` here, and `WalkThroughAssistantTest` in `assistant`,
 * which this module cannot see, for the part the configuration assistant builds (issue #2152).
 *
 * Theme: #DOCDR.
 */
class WalkThroughPage(val text: String) {
    private val lines = text.lines()

    /** Each marked line's marker, with its line's index. */
    private val markers: List<Pair<Int, String>> =
        lines.mapIndexedNotNull { i, line -> markerRegex.find(line)?.let { i to it.groupValues[1] } }

    /**
     * Each marked table, by its marker, as its rows: each a list of its cells, with Markdown's emphasis on the first
     * taken off. The header row and its rule are skipped.
     */
    val tables: Map<String, List<List<String>>> = buildMap {
        for ((i, marker) in markers) {
            if (marker.startsWith(entryMarkerPrefix) || marker == messageMarker) continue
            val rows = lines.drop(i + 1).takeWhile { it.trimStart().startsWith("|") }.drop(2).map { row ->
                val cells = row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                listOf(cells[0].removeSurrounding("**")) + cells.drop(1)
            }
            check(marker !in this) { "The walk-through marks two tables '$marker'." }
            put(marker, rows)
        }
    }

    /**
     * Each marked JSON block (`<!-- kdr-walk: entry=kdr:traitDef -->` on the line before its fence), parsed, by what its
     * marker names: the slot, and for an entry of a later change, the change after a space (`kdr:cfactDef approval`).
     */
    val jsonEntries: Map<String, Map<String, Any?>> = markers.filter { it.second.startsWith(entryMarkerPrefix) }.associate { (i, marker) ->
        marker.removePrefix(entryMarkerPrefix) to (fenced(i, "json").jsonMap() ?: error("The walk-through's '$marker' is not a JSON object."))
    }

    /** What part 1 has the reader say to the configuration assistant, as it reads unwrapped. */
    val assistantMessage: String
        get() = fenced(markers.single { it.second == messageMarker }.first, "text").lines().joinToString(" ") { it.trim() }

    /** The block fenced as [language] right after the marker on line [i]. */
    private fun fenced(i: Int, language: String): String {
        check(lines[i + 1].trim() == "```$language") { "The walk-through's marker on line ${i + 1} is not followed by a $language block." }
        return lines.drop(i + 2).takeWhile { it.trim() != "```" }.joinToString("\n")
    }

    /** The one value the table [key] gives for [label]. */
    fun cell(key: String, label: String): String = tables.getValue(key).single { it[0] == label }[1]

    /** What the form of [workflow] shows, on the form [gid] if any: each field by its label, as the page's tables name it. */
    fun shownFields(by: TestUser, workflow: String, gid: String?): Map<String, ShownField> {
        val view = by.getData(GEP.workflowView, buildMap { put(WFD.workflowId, workflow); gid?.let { put(GDF.gedraId, it) } })
        val defs = view[SCH.dDefs].toJsonMapOrEmpty()
        val layouts = view[WVF.fieldLayouts].toJsonMapOrEmpty()
        val out = linkedMapOf<String, ShownField>()
        for (trait in view[WFD.tasks].toJsonListOfMaps().flatMap { it[WFD.traits].toJsonListOfMaps() }) {
            val type = trait[WVF.schemaRef].toOptStr()!!.removePrefix(defsRefPrefix)
            val entries = layouts[type].toJsonMapOrEmpty()[SL.schemaFields].toJsonListOfMaps().associateBy { it[SL.field].toOptStr() }
            for ((key, raw) in defs[type].toJsonMapOrEmpty()[SCH.properties].toJsonMapOrEmpty()) {
                val schema = raw.toJsonMapOrEmpty()
                val entry = entries[key].orEmpty()
                val label = entry[SL.label].toOptStr() ?: schema[SCH.title].toOptStr() ?: key.replaceFirstChar { it.uppercase() }
                // The choices this form offers: its own list where it narrows the trait's, else the trait's.
                val choices = (entry[SL.choices] ?: schema[SCH.options]).toJsonListOfMaps()
                    .associate { it[SL.label].toOptStr()!! to it[SL.value].toOptStr()!! }
                out[label] = ShownField(trait[WFD.traitId].toOptStr()!!, key, choices)
            }
        }
        return out
    }

    /** The table [key] as the entries a save of [workflow]'s form sends, its labels and choices read off the form itself. */
    fun shownEntries(by: TestUser, key: String, workflow: String, gid: String?): List<Map<String, Any?>> {
        val fields = shownFields(by, workflow, gid)
        val byTrait = linkedMapOf<String, MutableMap<String, Any?>>()
        for ((label, shown) in tables.getValue(key)) {
            val field = fields[label]
                ?: error("The walk-through's '$label' is not a field of $workflow's form, whose fields are ${fields.keys}.")
            val value = if (field.choices.isEmpty()) shown else field.choices[shown]
                ?: error("'$shown' is not one of the choices $workflow's form offers for '$label': ${field.choices.keys}.")
            byTrait.getOrPut(field.traitId) { linkedMapOf() }[field.key] = value
        }
        return byTrait.map { (traitId, data) -> mapOf(GE.traitId to traitId, GE.data to data) }
    }

    /** Creates a form through a new client's starter New form, named as the table [key] says, and answers its id. */
    fun createForm(by: TestUser, key: String): String = by.postData(
        GEP.workflowSave,
        mapOf(
            WFD.workflowId to starterCreateWorkflow, GDF.taskId to starterCreateTask, GDF.saveId to starterCreateSave,
            GDF.entries to shownEntries(by, key, starterCreateWorkflow, null),
        ),
    )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!

    /** A field as a form shows it: its trait, its key, and the choices it offers, label to value -- none for a free field. */
    class ShownField(val traitId: String, val key: String, val choices: Map<String, String>)

    @Suppress("ConstPropertyName")
    companion object {
        /** The marker of a JSON block holding one entry: the slot it goes in follows, and the change it belongs to after a space. */
        private const val entryMarkerPrefix = "entry="

        /** The marker of what part 1 has the reader say to the assistant. */
        private const val messageMarker = "message"
        private const val defsRefPrefix = $$"#/$defs/"
        private val markerRegex = Regex("""^\s*<!--\s*kdr-walk:\s*(.*?)\s*-->\s*$""")

        /**
         * The creation workflow a new client starts with: its id, which the create makes from the template's label, and the
         * template's own task and save (`CoreWorkflowTemplates`), which declares no constants for them.
         */
        private const val starterCreateWorkflow = "newForm"
        private const val starterCreateTask = "identify"
        private const val starterCreateSave = "create"
    }
}
