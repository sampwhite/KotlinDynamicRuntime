package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.schema.SchPageRows
import com.dynamicruntime.common.schema.SchPageValues
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.indexPath
import com.dynamicruntime.common.schema.pageValues
import com.dynamicruntime.common.schema.tablesDeciding
import com.dynamicruntime.common.schema.valuesAtPath
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlinx.coroutines.awaitCancellation
import react.use
import react.useEffect

/*
 * The computed values of a form being edited (issue #2126): what a save would store in a trait's derived fields, worked out
 * from what is typed by the kernel's [pageValues], which the save's own code is under. A condition on one of them then draws,
 * marks, and takes off the fields it decides as the person types, as any other condition does, except that **a field taken off
 * keeps its text**: retyping 500 as 600 passes through nothing, 6, and 60, and a reason typed for the 500 is still there at
 * the end. The text stays in the form's own values, hidden, and is left out of everything checked or sent ([withoutRuledOut]).
 *
 * Only a friendly form does this. The endpoint catalog documents the wire, so there such a condition waits for the save.
 * Everything here but [useWorkedOut] is pure, and covered under `jsNodeTest`.
 */

/**
 * What a form worked out for one trait's data: its [values], and the fields its condition rules out, now that it can be read;
 * [ruledOut] is null when the condition is not on a computed value, or on one not known here.
 */
class WorkedOut(val values: SchPageValues, val ruledOut: Set<String>?)

/** A form's data grids, as its computed values read them: the page's [drafts], in the form's [scope] there. */
class FormTables(private val drafts: TableDrafts, private val scope: String = "") {
    /** The rows of the table field at [path], holding [value]; null while its grid has not read its file. */
    fun rowsAt(path: String, value: Any?): SchPageRows? {
        val key = TableDraftKey(scope, path)
        // It names no file and has nothing to upload: a save stores no summary of no table (see [liveSummaryValue]).
        if (value.toOptStr().isNullOrBlank() && !drafts.unsavedAt(key)) return SchPageRows(null)
        return drafts.rowsOf(key)?.let(::SchPageRows)
    }
}

/** A trait's data within a form's values: where it is, its type, and what it holds. */
private class TraitDataPlace(val path: String, val type: SchType, val data: Map<String, Any?>)

/**
 * Where a form of [type] holding [values] has a trait's data whole, which is where a trait's functions run: the form itself,
 * or the `data` of each entry it lists. Not an edit that merges into the stored data or deletes it: the page has not got what
 * the save will work from.
 */
private fun traitDataIn(type: SchType, values: Map<String, Any?>, opts: FormOpts): List<TraitDataPlace> {
    if (opts.derivedRootIsTraitData) return listOf(TraitDataPlace("", type, values))
    return type.properties.flatMap { (name, prop) ->
        val variants = prop.valueType.itemType?.variants?.takeIf { it.discriminator == GE.traitId } ?: return@flatMap emptyList()
        values[name].toJsonListOrEmpty().mapIndexedNotNull { i, element ->
            val entry = element.toJsonMapOrEmpty()
            val branch = variants.select(entry[GE.traitId].toOptStr()) ?: return@mapIndexedNotNull null
            val whole = GED.action !in branch.properties || entry[GED.action].toOptStr() == GedraEditAction.addOrReplace.name
            val dataType = branch.properties[GE.data]?.valueType
            val data = entry[GE.data] as? Map<*, *>
            if (!whole || dataType == null || data == null) return@mapIndexedNotNull null
            TraitDataPlace(childPath(indexPath(name, i), GE.data), dataType, data.toJsonMapOrEmpty())
        }
    }
}

/**
 * These options for a form of [type] now holding [values], with its computed values worked out ([FormOpts.workedOut]): to be
 * asked for again whenever the values change. [tables] are the page's grids, null where it has none. An input the form does not
 * draw for this viewer is not known, and nor is a value that reads it; one that another answer rules out has no value.
 */
fun FormOpts.workingOn(type: SchType, values: Map<String, Any?>, tables: FormTables? = null): FormOpts {
    val plain = if (workedOut.isEmpty()) this else copy(workedOut = emptyMap())
    if (!friendly) return plain
    val worked = traitDataIn(type, values, plain).filter { it.type.pageFunctions.isNotEmpty() }.associate { place ->
        val plan by lazy { editedFieldPlan(place.type, place.data, plain, place.path).associateBy { it.name } }
        val known = pageValues(
            place.type, place.data,
            tableRows = { field -> tables?.rowsAt(childPath(place.path, field), place.data[field]) },
            onPage = { field -> plan[field]?.let { it.hidden == null || it.hidden == FieldHidden.forbidden } == true },
        )
        place.path to WorkedOut(known, known.holds?.let { place.type.condition?.forbiddenWhen(it) })
    }
    return if (worked.isEmpty()) plain else plain.copy(workedOut = worked)
}

/** These options for the object at [path] of their form, drawn or judged as a form of its own. */
fun FormOpts.rootedAt(path: String): FormOpts =
    if (workedOut.isEmpty() || path.isEmpty()) this else copy(workedOut = listOfNotNull(workedOut[path]?.let { "" to it }).toMap())

/** Whether each condition on a computed value holds, by its object's path, as the kernel's checks take it (`SchOpts.workedOut`). */
fun Map<String, WorkedOut>.verdicts(): Map<String, Boolean> =
    entries.mapNotNull { (path, worked) -> worked.values.holds?.let { path to it } }.toMap()

/**
 * [values], a form's, as they are to be checked, sent, and compared: without the fields its computed values rule out
 * ([workedOut], worked out from these values), whose text the form keeps while it is open.
 */
fun withoutRuledOut(values: Map<String, Any?>, workedOut: Map<String, WorkedOut>): Map<String, Any?> =
    workedOut.entries.fold(values) { acc, (path, worked) ->
        val data = objectAt(acc, path)
        if (data == null || worked.ruledOut.orEmpty().none { it in data }) return@fold acc
        val left = data - worked.ruledOut.orEmpty()
        if (path.isEmpty()) left else withValueAt(acc, path, left)
    }

/**
 * [fresh], the values a form takes back from a save, with the text it was keeping out of sight in [values] ([workedOut] from
 * them), so that it is there still when an answer asks for its field. Entry by entry, where the entry is of the same trait.
 */
fun keepingRuledOut(fresh: Map<String, Any?>, values: Map<String, Any?>, workedOut: Map<String, WorkedOut>): Map<String, Any?> =
    workedOut.entries.fold(fresh) { acc, (path, worked) ->
        val kept = objectAt(values, path).orEmpty().filterKeys { it in worked.ruledOut.orEmpty() }
        val data = objectAt(acc, path)
        val entry = path.removeSuffix(".${GE.data}")
        val same = path.isEmpty() || objectAt(values, entry)?.get(GE.traitId) == objectAt(acc, entry)?.get(GE.traitId)
        if (kept.isEmpty() || data == null || !same) return@fold acc
        val back = kept + data
        if (path.isEmpty()) back else withValueAt(acc, path, back)
    }

private fun objectAt(values: Map<String, Any?>, path: String): Map<String, Any?>? =
    if (path.isEmpty()) values else (valuesAtPath(values, path).firstOrNull() as? Map<*, *>)?.toJsonMapOrEmpty()

/** The paths of the table fields in a form of [type] holding [values] whose rows decide what it draws beyond their own summary. */
fun decidingTables(type: SchType, values: Map<String, Any?>, opts: FormOpts): List<String> =
    if (!opts.friendly) emptyList()
    else traitDataIn(type, values, opts).flatMap { place -> place.type.tablesDeciding().map { childPath(place.path, it) } }

/**
 * The fields of an object of [type] holding [values] its condition keeps off the form: those it forbids for the answers as
 * they stand. Where the answer is a **computed** one, an [editable] form goes by what it [workedOut] (issue #2126). When it
 * could not (issue #2111) -- the save works it out, and the value stored before may no longer be it -- the fields it decides
 * are drawn, and the save says what was wrong. All but a counter's, which nobody types: asking for an id the save may then
 * refuse would leave the form unsaveable, and a create is given one by the server where it turns out to belong.
 */
fun forbiddenOnForm(type: SchType, values: Map<String, Any?>, editable: Boolean, workedOut: Boolean? = null): Set<String> {
    val condition = type.condition ?: return emptySet()
    condition.verdict(type, values, written = !editable, workedOut)?.let { return condition.forbiddenWhen(it) }
    return condition.undecidedOf(type).filterTo(mutableSetOf()) { type.properties[it]?.valueType?.counter != null }
}

/**
 * [plain], the options of a form of [type] on screen, with its computed values as it now stands ([workingOn]); as they are for
 * a form that is not [editable], which shows what is stored. The rows of a grid are its own, so the page is drawn again when
 * those of a table change that decides something here ([decidingTables]).
 */
fun useWorkedOut(plain: FormOpts, type: SchType, values: Map<String, Any?>, editable: Boolean): FormOpts {
    val drafts = use(TableDraftsContext)
    val scope = use(TableDraftsScopeContext)
    val deciding = if (editable && drafts != null) decidingTables(type, values, plain) else emptyList()
    useEffect(drafts, scope, deciding.joinToString()) {
        if (drafts == null || deciding.isEmpty()) return@useEffect
        val stops = deciding.map { path -> drafts.watchRows(TableDraftKey(scope, path)) { drafts.onChange() } }
        try {
            awaitCancellation()
        } finally {
            stops.forEach { it() }
        }
    }
    return if (editable) plain.workingOn(type, values, drafts?.let { FormTables(it, scope) }) else plain
}
