package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.keepPaths
import com.dynamicruntime.common.gedra.mergePaths
import com.dynamicruntime.common.gedra.namesField
import com.dynamicruntime.common.gedra.withoutRuledOut
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.causedBy
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.formRequirementFailures
import com.dynamicruntime.common.schema.isPathAtOrBelow
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/*
 * The pure steps of picking up a form from a site's own markup (issue #1977): what the page's controls hold, as each
 * trait's data; the problems with that data, by the same kernel rules the server runs; where on the page each problem
 * belongs; and, for the site's developer, the fields the page lacks and the names the workflow does not know. The DOM
 * code (`EmbedDom`) only reads the controls into [FormControl]s and writes the problems back, so everything that decides
 * anything is here, under `jsNodeTest`.
 *
 * **A control's name is the trait's id, a dot, and the field's path in the trait's data**: `inquiry.useCase`,
 * `kdr:name.name`, `address.city`, `items[0].qty`. A trait id has no dot, so the first dot ends it.
 */

/** One control of a page's form, as the DOM has it: its [name], its [kind], and what it holds. */
class FormControl(
    val name: String,
    /** An input's `type` (`text`, `checkbox`, `radio`, `date`, ...), `textarea`, or a select's `select-one` or `select-multiple`. */
    val kind: String,
    val value: String,
    val checked: Boolean = false,
    /** What a `select-multiple` has selected. */
    val selected: List<String> = emptyList(),
    /** Whether the page has it disabled, so that a form that creates one does not read it. */
    val disabled: Boolean = false,
    /** What is stored for its field, when it was filled and could not show it. */
    val unshown: Unshown? = null,
    /** Whether the page asks for its field's choices to be drawn on it (issue #2198). */
    val asks: Boolean = false,
    /** Whether what it holds is an answer: its choices were drawn, or the visitor changed it, so it is not only the page's writing. */
    val answered: Boolean = false,
    /** Whether a select holds its first option only because the browser starts it there, which nobody chose. */
    val byDefault: Boolean = false,
)

/**
 * A field's value its control could not show when it was filled (issue #2140), such as a choice the page's select does not
 * offer: the value [stored], and what the control [shown] instead, as [valuesOf] reads it. While it still holds that, the
 * visitor has not answered, so the field is sent as stored rather than cleared.
 */
class Unshown(val stored: Any?, val shown: Any?)

/**
 * Control kinds that hold nothing a form's data takes: buttons, a file, which a site's form does not send yet, and the
 * named elements a form lists beside its controls (a fieldset, an output).
 */
internal val notRead = setOf("submit", "button", "reset", "image", "file", "fieldset", "output")

/**
 * What the [controls] hold, by name, as the page's values (issue #1977):
 *
 * - **a checkbox alone under its name** is yes or no, unless [isList] says its field holds a list: then a list of its
 *   value when checked, and nothing when not;
 * - **several checkboxes under one name** are a list of the checked ones' values, and nothing when none is checked;
 * - **a radio group** is the checked one's value, and nothing when none is;
 * - **a multi-select** is a list of what it has selected, and nothing when it has none;
 * - **anything else** (text, a text area, a single select, a number, a date) is its text, which the field's schema then
 *   coerces: a number field takes `"12"` as 12, and an empty text is no value at all. Several under one name are a list.
 *
 * Buttons and file inputs are not read. Names keep the page's order. A field whose controls could not show its stored value,
 * and still hold what they did then, has that value ([Unshown]).
 */
fun valuesOf(controls: List<FormControl>, isList: (String) -> Boolean = { false }): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((name, group) in byName(controls)) {
        val unshown = stillUnshown(group, isList(name))
        val value = if (unshown != null) unshown.stored else valueOf(group, isList(name))
        if (value != null) out[name] = value
    }
    return out
}

/** The [controls] that hold a field's value, by name. */
private fun byName(controls: List<FormControl>): Map<String, List<FormControl>> =
    controls.filter { it.name.isNotEmpty() && it.kind !in notRead }.groupBy { it.name }

/** What the controls of one name, [group], hold, as [valuesOf] says; [isList] is whether their field holds a list. */
private fun valueOf(group: List<FormControl>, isList: Boolean): Any? = when (group.first().kind) {
    "checkbox" -> if (group.size == 1 && !isList) group.single().checked else group.filter { it.checked }.map { it.value }.ifEmpty { null }
    "radio" -> group.firstOrNull { it.checked }?.value
    "select-multiple" -> group.flatMap { it.selected }.ifEmpty { null }
    else -> if (group.size == 1) group.single().value else group.map { it.value }.filter { it.isNotEmpty() }.ifEmpty { null }
}

/** What the controls of one name could not show, while every one of them is as it was then; null otherwise. */
private fun stillUnshown(group: List<FormControl>, isList: Boolean): Unshown? =
    group.first().unshown?.takeIf { one -> group.all { it.unshown === one } && one.shown == valueOf(group, isList) }

/** The names of the [controls] whose field has a stored value they could not show, and that still do not answer it. */
fun unshownNames(controls: List<FormControl>, isList: (String) -> Boolean): List<String> =
    byName(controls).filter { (name, group) -> stillUnshown(group, isList(name)) != null }.keys.toList()

/**
 * What the [controls], just filled ([filledControl]), could not show of what is [stored], by control name (issue #2140): a
 * choice the page does not offer, a list in a text box, a text a date input does not take. A hidden control is the page's own
 * to fill, so whatever it holds is meant.
 */
fun unshownOf(controls: List<FormControl>, stored: Map<String, Any?>, isList: (String) -> Boolean): Map<String, Unshown> = buildMap {
    for ((name, group) in byName(controls)) {
        val value = stored[name]
        if (group.any { it.kind == "hidden" } || value == null || value == "" || value == emptyList<Any?>()) continue
        val shown = valueOf(group, isList(name))
        if (!shows(group, shown, value)) put(name, Unshown(value, shown))
    }
}

/** Whether the controls of one name, [group], which hold [shown], show the [stored] value. */
private fun shows(group: List<FormControl>, shown: Any?, stored: Any?): Boolean = when {
    stored is List<*> -> (shown as? List<*> ?: listOfNotNull(shown)).map(::textOf).sorted() == stored.map(::textOf).sorted()
    shown is Boolean -> shown == stored || shown && group.single().value == stored
    // A text area holds its line ends one way, however they were stored.
    else -> textOf(shown).replace("\r\n", "\n") == textOf(stored).replace("\r\n", "\n")
}

/** A field's [path] in a trait's data, split: a property's name, or a list index. Null when the path is not well formed. */
fun pathSegments(path: String): List<Any>? {
    if (path.isEmpty()) return null
    val out = mutableListOf<Any>()
    for (part in path.split('.')) {
        val name = part.substringBefore('[')
        if (name.isEmpty()) return null
        out.add(name)
        var rest = part.substring(name.length)
        while (rest.isNotEmpty()) {
            if (!rest.startsWith('[') || ']' !in rest) return null
            out.add(rest.substring(1, rest.indexOf(']')).toIntOrNull()?.takeIf { it >= 0 } ?: return null)
            rest = rest.substringAfter(']')
        }
    }
    return out
}

/** [segments] as a field's path: `lines[0].item` for `lines`, 0, and `item`. */
fun pathOf(segments: List<Any>): String = buildString {
    for (seg in segments) {
        if (seg is Int) {
            append("[$seg]")
        } else {
            if (isNotEmpty()) append('.')
            append(seg)
        }
    }
}

/** A control's [name] as its trait's id and the field's path, or null when it names no field (no dot, or nothing either side). */
fun splitName(name: String): Pair<String, String>? {
    val traitId = name.substringBefore('.', "")
    val path = name.substringAfter('.', "")
    return if (traitId.isEmpty() || pathSegments(path) == null) null else traitId to path
}

/** The control name of the field at [path] in trait [traitId]'s data: the trait's id alone for the data as a whole. */
fun nameOf(traitId: String, path: String): String = if (path.isEmpty()) traitId else "$traitId.$path"

/**
 * The page's [values] as each trait's data, by trait id: `inquiry.useCase` and `inquiry.budget` become one map under
 * `inquiry`, and `items[0].qty` a list of maps. A name that names no field is left out; [unknownNames] reports it.
 */
fun dataByTrait(values: Map<String, Any?>): Map<String, Map<String, Any?>> {
    val out = LinkedHashMap<String, MutableMap<String, Any?>>()
    for ((name, value) in values) {
        val (traitId, path) = splitName(name) ?: continue
        putAt(out.getOrPut(traitId) { LinkedHashMap() }, pathSegments(path)!!, value)
    }
    return out
}

/** Puts [value] at [segments] under [root], making the maps and lists on the way; a list grows to the index with nulls. */
@Suppress("UNCHECKED_CAST")
private fun putAt(root: MutableMap<String, Any?>, segments: List<Any>, value: Any?) {
    var holder: Any = root
    for ((i, seg) in segments.withIndex()) {
        val last = i == segments.lastIndex
        val next: () -> Any = { if (segments[i + 1] is Int) mutableListOf<Any?>() else LinkedHashMap<String, Any?>() }
        holder = when (seg) {
            is String -> {
                val map = holder as? MutableMap<String, Any?> ?: return
                if (last) { map[seg] = value; return }
                map[seg]?.takeIf { it is MutableMap<*, *> || it is MutableList<*> } ?: next().also { map[seg] = it }
            }
            else -> {
                val list = holder as? MutableList<Any?> ?: return
                val index = seg as Int
                while (list.size <= index) list.add(null)
                if (last) { list[index] = value; return }
                list[index]?.takeIf { it is MutableMap<*, *> || it is MutableList<*> } ?: next().also { list[index] = it }
            }
        }
    }
}

/**
 * How the rows of a page's lists are numbered in the data it sends (issue #2029). A page that adds and removes rows
 * leaves gaps (`lines[0]`, `lines[2]`), and may leave a row it added blank, so the embed closes them: **the rows a page
 * has are sent in the order of their indexes, numbered from 0, and a blank row is left out**: one whose text is all empty,
 * with nothing chosen. A lone checkbox is yes or no either way, so a row that has one is never blank ([fillsRow]).
 * What the server and the kernel say about a row is then said about it by the page's own index ([toPage]).
 *
 * A list is known by its path in the page's own numbering (`budget.lines`, `t.groups[3].members`), each to its rows'
 * indexes on the page, mapped to theirs in the data.
 */
class RowIndexes private constructor(private val kept: Map<String, Map<Int, Int>>) {
    /** [values]' names as the data numbers them, without those under a row left out. */
    fun dense(values: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((name, value) in values) toDense(name)?.let { out[it] = value }
        return out
    }

    /** [values] as each trait's data ([dataByTrait]), its lists closed up. */
    fun dataOf(values: Map<String, Any?>): Map<String, Map<String, Any?>> = dataByTrait(dense(values))

    /** The control [name] as the data numbers it, or null when it is under a row that is left out. */
    fun toDense(name: String): String? = renumber(name, toData = true)

    /** The field [name] of the data as the page numbers it: where on the page a problem with it is shown. */
    fun toPage(name: String): String = renumber(name, toData = false) ?: name

    /** [problems], each at its field as the page numbers it. */
    fun onPage(problems: List<FormProblem>): List<FormProblem> = problems.map { FormProblem(toPage(it.name), it.message) }

    private fun renumber(name: String, toData: Boolean): String? {
        val (traitId, path) = splitName(name) ?: return name
        val onPage = mutableListOf<Any>()
        val out = mutableListOf<Any>()
        for (seg in pathSegments(path)!!) {
            if (seg !is Int) {
                onPage.add(seg)
                out.add(seg)
                continue
            }
            val rows = kept[nameOf(traitId, pathOf(onPage))]
            if (toData) {
                out.add(rows?.get(seg) ?: return null)
                onPage.add(seg)
            } else {
                // A row the page does not have (a server's word about one past its rows) keeps its number.
                val page = rows?.entries?.firstOrNull { it.value == seg }?.key ?: seg
                out.add(page)
                onPage.add(page)
            }
        }
        return nameOf(traitId, pathOf(out))
    }

    companion object {
        /** The numbering of [values]' lists, by the page's names: each row kept unless everything under it is blank. */
        fun of(values: Map<String, Any?>): RowIndexes {
            val answered = LinkedHashMap<String, MutableMap<Int, Boolean>>()
            for ((name, value) in values) {
                val (traitId, path) = splitName(name) ?: continue
                val segments = pathSegments(path)!!
                for ((k, seg) in segments.withIndex()) {
                    if (seg !is Int) continue
                    val rows = answered.getOrPut(nameOf(traitId, pathOf(segments.subList(0, k)))) { HashMap() }
                    rows[seg] = rows[seg] == true || fillsRow(value)
                }
            }
            return RowIndexes(
                answered.mapValues { (_, rows) ->
                    rows.filterValues { it }.keys.sorted().withIndex().associate { (inData, onPage) -> onPage to inData }
                },
            )
        }
    }
}

/**
 * The names of a page's controls (issue #2140), which say what a form that edits one that exists speaks for ([fieldsOf]):
 * those it has [now]; those it had [before], when its data was loaded or it was last sent; and those it has now but
 * [disabled]. One it no longer has at all, such as the rows of a list the visitor removed, is still the page's, and is
 * cleared; one it has disabled is not read, as a browser sends none, and what is stored for it is kept.
 */
class PageNames(val now: Set<String>, val before: Set<String> = emptySet(), val disabled: Set<String> = emptySet()) {
    /** The names the page speaks for: those it has, and those it had and has no longer. */
    val speaking: Set<String> get() = now + (before - disabled)

    /** Every name the page speaks under: what it has had [before], the next time it is sent. */
    val all: Set<String> get() = now + before

    companion object {
        /** The names of the [controls] that hold a field's value, so not a button's, nor a file input's. */
        fun of(controls: List<FormControl>): Set<String> =
            controls.filter { it.name.isNotEmpty() && it.kind !in notRead }.mapTo(LinkedHashSet()) { it.name }
    }
}

/**
 * The fields a page with controls [names] speaks for, by trait id (issue #2140), as [GDF.pageFields] names them: each field's
 * path in its trait's data, down to a list, which is the page's whole, since its rows have nothing to match them by. The
 * form type a page fixes ([EmbedPlan.ftype]) is the page's too.
 */
fun fieldsOf(plan: EmbedPlan, names: PageNames): Map<String, Set<String>> {
    val out = names.speaking.mapNotNull(::splitName).groupBy({ it.first }) { (_, path) -> wholeOf(path) }
        .mapValues { it.value.toSet() }.toMutableMap()
    if (plan.ftype != null && plan.traitOf(GT.ftype) != null) out[GT.ftype] = setOf(GT.ftypeField)
    return out
}

/** The field a page speaks for with a control at [path]: the list it is in a row of, or else itself. */
private fun wholeOf(path: String): String = pathOf(pathSegments(path)!!.takeWhile { it is String })

/** What a page's controls say: the [values] they hold, by name, and which [names] the page speaks under. */
class PageRead(val values: Map<String, Any?>, val names: PageNames)

/**
 * Reads a page's [controls], the disabled ones among them, for [plan]; [before] are the names it had when it was last read
 * ([PageNames]). A disabled control is not read, but for one in a **list the page speaks for** on a form that edits one
 * (issue #2140): the list is sent whole, so a row shown but not offered for a change, or a choice so ticked, is sent as the
 * control has it, where leaving it out would remove it.
 */
fun readPage(plan: EmbedPlan, controls: List<FormControl>, before: Set<String> = emptySet()): PageRead {
    val isList = { name: String -> isListField(plan, name) }
    val (off, on) = controls.partition { it.disabled }
    val now = PageNames.of(on)
    val names = PageNames(now, before, PageNames.of(off) - now)
    if (plan.gedraId == null) return PageRead(valuesOf(on, isList), names)
    fun fieldOf(name: String): String? = splitName(name)?.let { (traitId, path) -> nameOf(traitId, wholeOf(path)) }
    val spoken = names.speaking.mapNotNullTo(HashSet(), ::fieldOf)
    // The choices of a list, or its texts, share a name; any other control of a name the page has enabled too is a stand-in.
    val read = controls.filter { c ->
        val field = fieldOf(c.name)
        !c.disabled || field in spoken && isList(field!!) && (c.name !in now || isList(c.name) && c.kind != "select-multiple")
    }
    return PageRead(valuesOf(read, isList), names)
}

/**
 * The page's [values] checked against [plan] as [checkForm] checks them, with its lists closed up ([RowIndexes]) and
 * each problem at its field as the page numbers it: what a submit sends, and shows. [names] are the page's controls'.
 */
fun checkPage(plan: EmbedPlan, values: Map<String, Any?>, names: PageNames): FormCheck {
    val rows = RowIndexes.of(values)
    val check = checkForm(plan, rows.dataOf(values), fieldsOf(plan, names))
    return FormCheck(check.entries, rows.onPage(check.problems), check.fields)
}

/** A problem with a form's data: the control [name] it is about, and the [message] to show. */
class FormProblem(val name: String, val message: String)

/**
 * A form's data checked (issue #1977): what each trait the form sends holds, coerced as the schema says ([entries]), and
 * what is wrong with it ([problems]). Nothing is sent while there are problems. For an edit, [fields] are those the page
 * speaks for in each of the [entries], by trait id (issue #2140), which are all its save writes; none for a create.
 */
class FormCheck(
    val entries: Map<String, Map<String, Any?>>,
    val problems: List<FormProblem>,
    val fields: Map<String, Set<String>> = emptyMap(),
)

/**
 * Checks [data] (by trait id, as [dataByTrait] gives it) against [plan]: each trait the task collects for the form's type
 * ([EmbedPlan.traitsFor]) that the page gave a value for, or that the task requires, through the kernel's
 * `coerceAndValidate` as a request (`forInput`) and then its form requirements under the workflow's layouts
 * (`formRequirementFailures`). The same rules the save runs, so a page neither sends what the server would refuse nor
 * refuses what it would take. A page fixing the form's type sends that type, whatever a control of its own says. Data
 * for a trait the task does not collect is not sent.
 *
 * **An optional trait whose controls the visitor left blank is not given**: empty text and an unchecked lone checkbox
 * hold no answer, so it is not sent, and its own required fields are not asked for. A required trait is sent as it is,
 * so an unchecked box there is its answer, no.
 *
 * **A form that edits one** speaks only for the [fields] the page has controls for (issue #2140): each trait is checked, and
 * sent, as what is stored with the page's answers over it ([mergePaths]), the entry the save will leave. So a required field
 * the page does not show is not asked for while the form has it, and a trait with no control on the page is not sent. A field
 * it does not show that its answers rule out is dropped, as the save drops it ([withoutRuledOut]). An
 * optional trait left blank is not given only where nothing was stored for those fields: one the visitor emptied is sent, so
 * that its answers are cleared.
 */
fun checkForm(plan: EmbedPlan, data: Map<String, Map<String, Any?>>, fields: Map<String, Set<String>> = emptyMap()): FormCheck {
    if (plan.gedraId != null) return checkEdit(plan, data, fields)
    val entries = LinkedHashMap<String, Map<String, Any?>>()
    val problems = mutableListOf<FormProblem>()
    for (trait in plan.traitsFor(data)) {
        val given = when {
            trait.traitId == GT.ftype && plan.ftype != null -> data[GT.ftype].orEmpty() + ftypeData(plan.ftype)
            else -> data[trait.traitId]?.takeIf { trait.required || holdsAnswer(it) }
        }
        if (given == null && !trait.required) continue
        val failures = failuresOf(trait.type, given.orEmpty(), plan)
        entries[trait.traitId] = failures.first
        failures.second.mapTo(problems) { FormProblem(nameOf(trait.traitId, it.path), it.userMessage ?: it.message) }
    }
    return FormCheck(entries, problems)
}

/** [checkForm] of a form that edits one, whose page speaks for [fields]. */
private fun checkEdit(plan: EmbedPlan, data: Map<String, Map<String, Any?>>, fields: Map<String, Set<String>>): FormCheck {
    val entries = LinkedHashMap<String, Map<String, Any?>>()
    val problems = mutableListOf<FormProblem>()
    val sent = LinkedHashMap<String, Set<String>>()
    for (trait in plan.traitsFor(data)) {
        val own = fields[trait.traitId] ?: continue
        val given = data[trait.traitId].orEmpty() +
            (if (trait.traitId == GT.ftype && plan.ftype != null) ftypeData(plan.ftype) else emptyMap())
        val stored = plan.stored[trait.traitId].orEmpty()
        if (!trait.required && !holdsAnswer(given) && !holdsAnswer(keepPaths(stored, own))) continue
        val left = withoutRuledOut(trait.type, mergePaths(stored, given, own), own)
        val (entry, found) = failuresOf(trait.type, left, plan)
        // A problem the form already had in a field the page does not show is neither the visitor's nor theirs to fix, and the
        // save takes it as it is (issue #2139). One the page shows stays, since there it can be put right.
        val (unseen, seen) = found.partition { f ->
            !f.formRequirement && own.none { isPathAtOrBelow(f.path, it) || isPathAtOrBelow(it, f.path) }
        }
        val caused = unseen.causedBy(stored, entry) { failuresOf(trait.type, stored, plan).second }
        val failures = found.filter { it in seen || it in caused }
        entries[trait.traitId] = entry
        // A name the trait has no field for is this check's to report, or nothing; the save refuses one.
        sent[trait.traitId] = own.filterTo(LinkedHashSet()) { namesField(trait.type, it) }
        failures.mapTo(problems) { FormProblem(nameOf(trait.traitId, it.path), it.userMessage ?: it.message) }
    }
    return FormCheck(entries, problems, sent)
}

/**
 * Whether [value], under a row of a list, keeps the row ([RowIndexes]): a text that is not empty, a choice, or a lone
 * checkbox's yes or no. Unlike [holdsAnswer], an unchecked box counts, so a row of yes-or-no questions answered no stays.
 */
private fun fillsRow(value: Any?): Boolean = when (value) {
    null -> false
    is String -> value.isNotEmpty()
    is List<*> -> value.any { fillsRow(it) }
    else -> true
}

/** Whether [value] holds anything a visitor answered: a text that is not empty, a checked box, or a choice. */
private fun holdsAnswer(value: Any?): Boolean = when (value) {
    null, false -> false
    is String -> value.isNotEmpty()
    is Map<*, *> -> value.values.any { holdsAnswer(it) }
    is List<*> -> value.any { holdsAnswer(it) }
    else -> true
}

/** [data] coerced against [type], with the schema's failures and then the form's. */
private fun failuresOf(type: SchType, data: Map<String, Any?>, plan: EmbedPlan): Pair<Map<String, Any?>, List<SchFailure>> {
    val result = coerceAndValidate(type, data, SchOpts(forInput = true))
    val coerced = result.value.toJsonMapOrEmpty()
    return coerced to (result.failures + formRequirementFailures(type, plan.layouts, coerced))
}

/**
 * Where on the page a problem about control [name] is shown: that name when the page has it among its [places] (the
 * names of its controls, and of its `data-kdr-error-for` elements), else the nearest enclosing field it has (`items[0]`,
 * then `items`, for `items[0].qty`), else null, for the form's own error element.
 */
fun placeOf(name: String, places: Set<String>): String? {
    var at = name
    while (true) {
        if (at in places) return at
        val cut = maxOf(at.lastIndexOf('.'), at.lastIndexOf('['))
        if (cut <= 0) return null
        at = at.substring(0, cut)
    }
}

/**
 * A development check of a page's form against its workflow (issue #1977): the required fields the page has no control
 * for ([missing]), and the controls whose names the workflow does not know ([unknown]). Most mistakes in a site's markup
 * show up here before anyone submits.
 */
class FormMismatch(val missing: List<String>, val unknown: List<String>) {
    val isEmpty: Boolean get() = missing.isEmpty() && unknown.isEmpty()
}

/**
 * [plan] against the control [names] a page's form has: see [FormMismatch]. The required fields are those of the form
 * type the page's [data] holds now, of the traits the task requires and those the page has a control for; a name is
 * known when any type's traits have its field. For a form that edits one, a field the form already has is not missed (issue
 * #2140), since the save keeps it.
 */
fun mismatchOf(plan: EmbedPlan, names: Collection<String>, data: Map<String, Map<String, Any?>> = emptyMap()): FormMismatch {
    val missing = mutableListOf<String>()
    for (trait in plan.traitsFor(data)) {
        if (plan.ftype != null && trait.traitId == GT.ftype) continue
        // An optional trait the page has no control for is one it does not offer; its own required fields are not missed.
        if (!trait.required && names.none { splitName(it)?.first == trait.traitId }) continue
        val stored = plan.stored[trait.traitId]
        val required = failuresOf(trait.type, stored.orEmpty(), plan).second
            .filter { it.code == SchFailCode.missingRequired }
            .map { nameOf(trait.traitId, it.path) }
            .distinct()
        val wanted = required.ifEmpty { if (trait.required && stored == null) listOf(trait.traitId) else emptyList() }
        wanted.filterTo(missing) { field -> names.none { it == field || it.startsWith("$field.") || it.startsWith("$field[") } }
    }
    return FormMismatch(missing, unknownNames(plan, names))
}

/** The [names] that name no field of a trait [plan] collects. */
fun unknownNames(plan: EmbedPlan, names: Collection<String>): List<String> = names.distinct().filter { name ->
    val (traitId, path) = splitName(name) ?: return@filter true
    val trait = plan.traitOf(traitId) ?: return@filter true
    typeAt(trait.type, pathSegments(path)!!) == null
}

/** Whether the control [name] is for a field of [plan] that holds a list, so a lone checkbox under it is one choice. */
fun isListField(plan: EmbedPlan, name: String): Boolean {
    val (traitId, path) = splitName(name) ?: return false
    val type = typeAt(plan.traitOf(traitId)?.type ?: return false, pathSegments(path)!!) ?: return false
    return type.variants == null && type.jsonType == SCT.array
}

/**
 * The type of the field [segments] lead to in [type], or null when there is no such field. A type whose fields depend
 * on a value (a union) is taken to have whatever is asked of it, since which branch applies is the data's to say: the
 * walk stops there, with the union.
 */
internal fun typeAt(type: SchType, segments: List<Any>): SchType? {
    var at = type
    for (seg in segments) {
        if (at.variants != null) return at
        at = when (seg) {
            is String -> at.properties[seg]?.valueType ?: return null
            else -> at.itemType ?: return null
        }
    }
    return at
}

/** Each problem's message, by where it is shown: [placeOf] each, joined when several land on one place. */
fun problemsByPlace(problems: List<FormProblem>, places: Set<String>): Map<String?, String> =
    problems.groupBy { placeOf(it.name, places) }.mapValues { (place, list) ->
        list.joinToString(" ") { if (place == it.name) it.message else "${it.name}: ${it.message}" }
    }

/**
 * The problems a save's refusal names (its error's `failures`, each with the trait it is about and a path into the
 * entry), as [FormProblem]s: what the server found that the page's own check could not, such as a value another form
 * already holds.
 */
fun refusedProblems(failures: List<Map<String, Any?>>): List<FormProblem> = failures.mapNotNull { f ->
    val traitId = f[GE.traitId].toOptStr() ?: return@mapNotNull null
    val path = f[EP.failurePath].toOptStr().orEmpty().let { if (it == GE.data) "" else it.removePrefix("${GE.data}.") }
    FormProblem(nameOf(traitId, path), f[EP.failureUserMessage].toOptStr() ?: f[EP.failureMessage].toOptStr().orEmpty())
}

/**
 * Each field of a form's [data] (by trait id, as a view's entries give it) by the name of the control that shows it
 * (issue #2029): `budget.lines[0].item` to its value. A list is given under its own name too, for the checkboxes or the
 * multi-select that show a list of choices.
 */
fun controlValuesOf(data: Map<String, Map<String, Any?>>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    fun walk(name: String, value: Any?) {
        when (value) {
            is Map<*, *> -> value.forEach { (k, v) -> walk("$name.$k", v) }
            is List<*> -> {
                out[name] = value
                value.forEachIndexed { i, v -> walk("$name[$i]", v) }
            }
            else -> out[name] = value
        }
    }
    for ((traitId, fields) in data) fields.forEach { (k, v) -> walk(nameOf(traitId, k), v) }
    return out
}

/**
 * [control] as it shows [value], the field's stored value: a checkbox checked when the value is yes or, for a list, holds
 * the box's value; a radio button checked when the value is its own; a multi-select with the list's values selected; and
 * any other control holding the value as text. A value of a shape the control cannot show (a list in a text box) leaves
 * it as it is, as does a button.
 */
fun filledControl(control: FormControl, value: Any?): FormControl {
    fun with(value: String = control.value, checked: Boolean = control.checked, selected: List<String> = control.selected) =
        FormControl(control.name, control.kind, value, checked, selected, control.disabled, asks = control.asks, answered = control.answered)
    return when (control.kind) {
        in notRead, "hidden" -> control
        "checkbox" -> {
            val checked = if (value is List<*>) value.any { textOf(it) == control.value } else value == true || value == control.value
            with(checked = checked)
        }
        "radio" -> with(checked = value != null && textOf(value) == control.value)
        "select-multiple" -> with(selected = (value as? List<*>)?.map(::textOf) ?: listOfNotNull(value?.let(::textOf)))
        else -> if (value is Map<*, *> || value is List<*>) control else with(value = textOf(value))
    }
}

/** [value] as a control's text: nothing as empty, and a whole number without a decimal point. */
private fun textOf(value: Any?): String = when (value) {
    null -> ""
    is Double -> if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()
    else -> value.toString()
}
