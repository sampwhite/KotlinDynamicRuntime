package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchProperty
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.childPath
import com.dynamicruntime.common.schema.failure
import com.dynamicruntime.common.schema.fieldLabelOf
import com.dynamicruntime.common.schema.gridListRowType
import com.dynamicruntime.common.schema.indexPath
import com.dynamicruntime.common.util.fmt
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/*
 * Naming a failure's field where it is shown away from it (issue #1918): a validation message names no field, since it is
 * read under one, so a place that lists failures puts in front what its own form calls each.
 */

/** [message] with [label] in front, as a list of failures shows it; the message alone when there is no label. */
fun labeledMessage(label: String, message: String): String = if (label.isEmpty()) message else "$label: $message"

private val pathStep = Regex("""([^.\[\]]+)|\[(\d+)\]""")

/** Where a failure is on a form (issue #1918): the way to its [label], the field, as the form draws it, and what it holds. */
private class FailurePlace(
    val label: String,
    val name: String,
    val prop: SchProperty?,
    val copy: LayoutCopy?,
    /** The type of the value at fault: the field's, or a list's element's. */
    val type: SchType?,
    val value: Any?,
)

private fun placeOf(type: SchType, values: Map<String, Any?>, path: String, opts: FormOpts): FailurePlace {
    val steps = pathStep.findAll(path).map { it.groupValues[1].ifEmpty { it.groupValues[2].toInt() } }.toList()
    val labels = mutableListOf<String>()
    var at: SchType? = type
    var value: Any? = values
    var name = ""
    var prop: SchProperty? = null
    var copy: LayoutCopy? = null
    var i = 0
    while (i < steps.size) {
        val step = steps[i++]
        if (step is Int) {
            labels.add("${step + 1}")
            at = at?.itemType
            value = value.toJsonListOrEmpty().getOrNull(step)
            continue
        }
        name = step.toString()
        val data = value.toJsonMapOrEmpty()
        val owner = at?.variants?.let { it.select(data[it.discriminator].toOptStr()) } ?: at
        prop = owner?.properties?.get(name)
        copy = owner?.let { layoutCopy(it, name, data, opts) }
        // A key of a map is data, shown as it is.
        val label = if (prop == null && owner?.additionalValueType != null) name else fieldLabelOf(name, prop, copy?.label)
        val fieldType = prop?.valueType ?: owner?.additionalValueType
        value = data[name]
        val elementType = fieldType?.itemType
        val index = steps.getOrNull(i) as? Int
        if (elementType == null || index == null) {
            labels.add(label)
            at = fieldType
            continue
        }
        i++
        val elements = value.toJsonListOrEmpty()
        val entryLabel = entryLabelFor(copy, opts)
        val headings = elements.mapIndexed { n, element ->
            elementRowHeader(elementType, element.toJsonMapOrEmpty(), n, true, opts.fieldLayouts, entryLabel)
        }
        val heading = headings.getOrNull(index)
        if (heading == null || copy?.entry?.entryLabel == null && heading == entryHeading(opts.entryLabel, index)) labels.add(label)
        labels.add(heading?.let { distinctHeadings(headings)[index] } ?: entryHeading(entryLabel, index))
        at = elementType
        value = elements.getOrNull(index)
    }
    return FailurePlace(labels.joinToString(", "), name, prop, copy, at, value)
}

/**
 * The way to the field at [path] of a form of [type] holding [values], as the form draws it with [opts]: each step's label
 * ("Venue, City"), and an element of a list by the form's heading for it ("Co-speaker 2, Email"). The list's own label goes
 * before a heading that is only the form's default ("Lines, Entry 3"), which does not say what it is an entry of. Empty for
 * the whole form. Pure, and covered under `jsNodeTest`.
 */
fun failureLabel(type: SchType, values: Map<String, Any?>, path: String, opts: FormOpts): String =
    placeOf(type, values, path, opts).label

/**
 * What the server said is wrong with an entry (issue #1918), in a refused write or a workflow's problems: the trait, where
 * in its data, the failure's code, the platform's [message] and the schema author's, the choices there are, and the entry's
 * key when its trait may have several. [value] is the one refused, when it says.
 */
data class RefusedFailure(
    val traitId: String,
    val path: String,
    val code: String,
    val message: String,
    val userMessage: String? = null,
    val options: List<SchOption>? = null,
    val value: String? = null,
    val entryKey: Map<String, Any?> = emptyMap(),
)

/** [f], a failure of an entry as the wire carries it. */
fun refusedFailure(traitId: String, f: Map<String, Any?>): RefusedFailure = RefusedFailure(
    traitId = traitId,
    path = pathInData(f[EP.failurePath].toOptStr().orEmpty()),
    code = f[EP.failureCode].toOptStr().orEmpty(),
    message = f[EP.failureMessage].toOptStr().orEmpty(),
    userMessage = f[EP.failureUserMessage].toOptStr(),
    options = f[EP.failureOptions].toJsonListOfMaps().ifEmpty { null }?.map {
        val value = it[SCH.value].toOptStr().orEmpty()
        SchOption(value, it[SCH.label].toOptStr() ?: value)
    },
    value = f[UNQ.value].toOptStr(),
    entryKey = f[EP.failureEntryKey].toJsonMapOrEmpty(),
)

/** The failures of entries [e] carries, when it is a write's refusal that says; else none. */
fun refusedFailures(e: Throwable): List<RefusedFailure> =
    (e as? ApiError)?.extraData?.get(EP.failures).toJsonListOfMaps().mapNotNull { f ->
        f[GE.traitId].toOptStr()?.let { refusedFailure(it, f) }
    }

/** [path] of a failure of an entry, from the entry's data, which is what a form of one trait draws. */
fun pathInData(path: String): String = if (path == GE.data) "" else path.removePrefix("${GE.data}.")

/**
 * What a form of [type] holding [values] says of [failure], drawn with [opts], as it would under the field: the layout's
 * message for it, else the schema author's with the form's own label, else the platform's. The one the server worded stands
 * when a message needs a value this form does not have. Pure, and covered under `jsNodeTest`.
 */
fun failureWords(type: SchType, values: Map<String, Any?>, failure: RefusedFailure, opts: FormOpts): String {
    val place = placeOf(type, values, failure.path, opts)
    val code = SchFailCode.entries.firstOrNull { it.name == failure.code }
    val told = code?.let { SchFailure(failure.path, it, failure.message, failure.options, userMessage = failure.userMessage) }
        ?: return failure.userMessage ?: failure.message
    val given = failure.value ?: place.value
    // A template that could not be filled in is shown as written, which is no message for a reader.
    fun filled(text: String?): String? = text?.takeUnless { $$"${" in it }
    val prop = place.prop
    if (prop != null) {
        filled(layoutErrorMessage(place.copy, prop, place.name, given, told))?.let { return it }
        val worded = place.type?.failure(failure.path, code, failure.message, failure.options, given)
            ?.called(fieldLabelOf(place.name, prop, place.copy?.label))
        filled(worded?.userMessage)?.let { return it + choicesSuffix(told) }
    }
    return (failure.userMessage ?: failure.message) + choicesSuffix(told)
}

/**
 * What to show for a save that failed with [e] (issue #1918): the failures it says, each as [textOf] has it -- with what this
 * page calls its field in front; as [userFacingError] has it for a failure that says none.
 */
fun saveError(e: Throwable, textOf: (RefusedFailure) -> String): DisplayError {
    val shown = userFacingError(e)
    val refused = refusedFailures(e)
    if (refused.isEmpty()) return shown
    val ref = (e as? ApiError)?.traceId?.let { " (ref: $it)" }.orEmpty()
    return DisplayError(refused.joinToString(" ") { textOf(it) } + ref, DisplayError.Kind.message)
}

/** What a page says beside Save when what is wrong is marked at [count] fields of its form, which may be scrolled away. */
fun seeMarked(count: Int): DisplayError =
    DisplayError.expected(if (count == 1) "See the field marked above." else "See the fields marked above.")

/**
 * What a page says beside a Save its own check stopped (issue #2111): to see the [marked] fields, when any are, and then
 * what is wrong with those its form does not draw, each as [unseen] words it, since nothing above shows it. Null when there
 * is neither. Pure, and covered under `jsNodeTest`.
 */
fun stoppedSave(marked: Int, unseen: List<String>): DisplayError? {
    val said = listOfNotNull(seeMarked(marked).text.takeIf { marked > 0 }) + unseen
    return if (said.isEmpty()) null else DisplayError.expected(said.joinToString(" "))
}

/**
 * Whether a form section of [type] holding [values], drawn with [opts], draws the field [failure] is at. Each object on the
 * way to it has a layout and rules of its own, so each is asked, as the form asks it when it draws that object; a field drawn
 * as one control, such as a map or a grid, shows whatever is wrong inside it. Pure.
 */
fun drawsFailure(type: SchType, values: Map<String, Any?>, failure: SchFailure, opts: FormOpts): Boolean {
    var at = type
    var value: Any? = values
    var path = ""
    for (step in pathStep.findAll(failure.path)) {
        val name = step.groupValues[1]
        if (name.isEmpty()) {
            val index = step.groupValues[2].toInt()
            path = indexPath(path, index)
            at = at.itemType ?: return true
            value = value.toJsonListOrEmpty().getOrNull(index)
            continue
        }
        if (path.isNotEmpty() && !isStructuredObject(at)) return true
        val data = value.toJsonMapOrEmpty()
        // A union's choice is drawn by the union, and its other fields by the branch chosen.
        if (name == at.variants?.discriminator) return true
        val owner = at.variants?.let { it.select(data[it.discriminator].toOptStr()) } ?: at
        val drawn = editedFieldPlan(owner, data, opts, path).firstOrNull { it.name == name && it.hidden == null } ?: return false
        path = childPath(path, name)
        at = drawn.prop.valueType
        value = data[name]
        if (at.gridListRowType() != null && layoutCopy(owner, name, data, opts)?.entry?.asGrid == true) return true
    }
    return path.isNotEmpty()
}

/** What a page says beside Save while a refusal is shown under the field it is about ([UniqueChecks.refusedShown]). */
val refusedAtField: DisplayError = seeMarked(1)

/** Whether this failure is about the entry of trait [traitId] holding [data]: of its trait, and with its key if it has one. */
private fun RefusedFailure.isAbout(traitId: String?, data: Map<String, Any?>): Boolean =
    traitId == this.traitId && entryKey.all { (k, v) -> data[k].fmt() == v.fmt() }

/** The index, in [values]' [list] of entries, of the one [failure] is about; -1 when it has none. */
private fun entryIndexOf(values: Map<String, Any?>, list: String, failure: RefusedFailure): Int =
    values[list].toJsonListOfMaps().indexOfFirst { failure.isAbout(it[GE.traitId].toOptStr(), it[GE.data].toJsonMapOrEmpty()) }

/**
 * A save the server refused (issue #2111): what it [sent], as the form held it, and the [failures] it was told. The form
 * marks each field for as long as its entry holds what was sent, so a mark needs no clearing: any change to the entry may be
 * the one that answers it, such as lowering an amount that needed a reason.
 */
class RefusedSave(val sent: Map<String, Any?>, val failures: List<RefusedFailure>)

/** [failure] of a form of [type] holding [values], for the form to draw under the field, worded there as any other. */
private fun markOf(type: SchType, values: Map<String, Any?>, failure: RefusedFailure): SchFailure? {
    // A code this page does not know is said beside Save only.
    val code = SchFailCode.entries.firstOrNull { it.name == failure.code } ?: return null
    val place = placeOf(type, values, failure.path, FormOpts())
    // The author's message made again here, so that the field can name itself in it as the form does.
    val worded = place.type?.failure(failure.path, code, failure.message, failure.options, failure.value ?: place.value)
        ?.takeIf { f -> f.userMessage?.let { $$"${" !in it } == true }
    return worded ?: SchFailure(failure.path, code, failure.message, failure.options, userMessage = failure.userMessage)
}

/**
 * The failures of [refused], a save whose `sent` is each trait's values, to draw on a form of the trait [traitId] of data type
 * [type] now holding [data]. Pure, and covered under `jsNodeTest`.
 */
fun refusedInTrait(refused: RefusedSave?, traitId: String, type: SchType, data: Map<String, Any?>): List<SchFailure> {
    if (refused == null || refused.sent[traitId].toJsonMapOrEmpty() != data) return emptyList()
    return refused.failures.filter { it.isAbout(traitId, data) }.mapNotNull { markOf(type, data, it) }
}

/**
 * The failures of [refused] to draw on a form of [inputType] whose [values] hold a [list] of entries, as its `sent` does, each
 * at the path its entry now has. Pure, and covered under `jsNodeTest`.
 */
fun refusedInEntries(refused: RefusedSave?, inputType: SchType?, values: Map<String, Any?>, list: String): List<SchFailure> {
    if (refused == null) return emptyList()
    return refused.failures.mapNotNull { failure ->
        val type = entryDataType(inputType, list, failure.traitId) ?: return@mapNotNull null
        fun dataIn(from: Map<String, Any?>) =
            from[list].toJsonListOfMaps().getOrNull(entryIndexOf(from, list, failure))?.get(GE.data).toJsonMapOrEmpty()
        val at = entryIndexOf(values, list, failure)
        val data = dataIn(values)
        if (at < 0 || data != dataIn(refused.sent)) return@mapNotNull null
        markOf(type, data, failure)?.let { mark ->
            mark.copy(path = listOf("$list[$at].${GE.data}", mark.path).filter { it.isNotEmpty() }.joinToString("."))
        }
    }
}

/**
 * What a form whose [values] hold a [list] of entries says of [failure] (issue #1918): the entry as the form heads its
 * section, its key with it when its trait may have several ("Yearly — 2024"), then the field as it labels it, then the
 * words. [inputType] is the form's, and [opts] how it is drawn. Pure, and covered under `jsNodeTest`.
 */
fun entryFailureText(inputType: SchType?, values: Map<String, Any?>, list: String, failure: RefusedFailure, opts: FormOpts): String {
    val variants = inputType?.properties?.get(list)?.valueType?.itemType?.variants
    val trait = variants?.let { friendlyBranchLabel(it, failure.traitId, opts.fieldLayouts) } ?: failure.traitId
    val key = failure.entryKey.values.joinToString(", ") { displayValue(it) }
    val name = if (key.isEmpty()) trait else "$trait — $key"
    val type = entryDataType(inputType, list, failure.traitId) ?: return labeledMessage(
        listOf(name, failure.path).filter { it.isNotEmpty() }.joinToString(", "), failure.userMessage ?: failure.message,
    )
    val data = values[list].toJsonListOfMaps().getOrNull(entryIndexOf(values, list, failure))?.get(GE.data).toJsonMapOrEmpty()
    val label = listOf(name, failureLabel(type, data, failure.path, opts)).filter { it.isNotEmpty() }.joinToString(", ")
    return labeledMessage(label, failureWords(type, data, failure, opts))
}

/**
 * The path, in a form of [inputType] whose [values] hold a [list] of entries, of [field] of the entry of [traitId], when the
 * form draws it with [opts]; null otherwise. Pure, and covered under `jsNodeTest`.
 */
fun drawnEntryField(inputType: SchType?, values: Map<String, Any?>, list: String, traitId: String, field: String, opts: FormOpts): String? {
    val entries = values[list].toJsonListOfMaps()
    val at = entries.indexOfFirst { it[GE.traitId] == traitId }.takeIf { it >= 0 } ?: return null
    val type = entryDataType(inputType, list, traitId) ?: return null
    val data = "$list[$at].${GE.data}"
    return "$data.$field".takeIf { drawsField(type, entries[at][GE.data].toJsonMapOrEmpty(), field, opts.rootedAt(data)) }
}

/** How a page draws a form of this catalog's types, for naming its fields and asking which it draws (issue #1918). */
fun Catalog.formOpts(entryLabel: String): FormOpts = FormOpts(
    friendly = true, gateAllows = buildCfactGate(cfacts), fieldLayouts = fieldLayouts, countersOnSave = countersOnSave,
    entryLabel = entryLabel,
)
