package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.PRES
import com.dynamicruntime.common.schema.SchProperty
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.indexPath
import com.dynamicruntime.common.schema.isDataFile
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import react.ChildrenBuilder
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import web.cssom.ClassName
import web.dom.ElementId

/**
 * A form's list fields (moved out of `SchemaForm.kt`, issue #1938): a list of objects as a section per entry or as a
 * grid, a list of single values as a column of widgets, and a list of files uploaded from its field. What a list
 * offers as it grows -- its room, its count, its Add button's words -- is decided in `ListLimits.kt`.
 */

/**
 * A list-of-objects field: each element is its own indented sub-form under an "i" header (the index
 * convention the response renderer already uses), with the "add" control after the last one, where an "append"
 * belongs. Removing the final element drops the whole field unless it is required, so an optional list does
 * not linger as an empty array in the payload.
 */
internal fun ChildrenBuilder.renderObjectList(
    name: String,
    prop: SchProperty,
    required: Boolean,
    value: Any?,
    elementType: SchType,
    seen: Set<String>,
    editable: Boolean,
    path: String,
    errors: FieldErrors,
    emit: (Any?) -> Unit,
    omit: () -> Unit,
    opts: FormOpts,
    copy: LayoutCopy? = null,
) {
    val elements = value.toJsonListOrEmpty()
    val messages = errors.messagesAt(path)
    fieldFrame(name, prop, required, path, messages, opts, copy, value = value, editable = editable)

    val typeName = elementType.name
    val childSeen = if (typeName != null) seen + typeName else seen
    // A keyed element (issue #487) reads by its primary-key value -- "Yearly — 2024" -- so several entries of one trait
    // are told apart at a glance. Computed once, for the whole list, so the row's header and its remove button's label
    // name the same thing, and two that would read alike on a friendly form are numbered apart (issue #1714).
    val headers = elements.mapIndexed { i, element ->
        elementRowHeader(elementType, element.toJsonMapOrEmpty(), i, opts.friendly, opts.fieldLayouts, entryLabelFor(copy, opts))
    }.let { if (opts.friendly) distinctHeadings(it) else it }
    elements.forEachIndexed { i, element ->
        val elementPath = indexPath(path, i)
        // A failure against the element *itself* rather than one of its fields -- an element that is not an
        // object at all, say. Its fields each have a row; until now the element did not, so this was the one
        // failure inside a list with nowhere of its own to appear.
        val elementMessages = errors.messagesAt(elementPath).map { it.called(fieldLabel(name, prop, opts, copy)) }
        val header = headers[i]
        // One the page holds as it is (issue #2065) is read while the others are edited.
        val elementEditable = editable && !opts.elementHeld(element.toJsonMapOrEmpty())
        div {
            className = ClassName("nested")
            div {
                id = ElementId(fieldRowId(elementPath))
                tabIndex = -1
                className = ClassName(rowClass(elementMessages))
                span {
                    className = ClassName("type-hint")
                    // A friendly header has no index, so its path is its tooltip: what a debug summary names it by.
                    if (opts.friendly) title = elementPath
                    +header
                }
                // What the page knows about this element (issue #857) -- a locked section -- said on the element.
                opts.elementNote(elementPath, element.toJsonMapOrEmpty())?.let { note ->
                    span {
                        className = ClassName("element-note")
                        +note
                    }
                }
                if (elementEditable) {
                    removeControl(if (opts.friendly) header else "$name $header") {
                        // Noted against the list, not the element: removing re-indexes everything after it, so
                        // a failure held against element 2 would end up pointing at what used to be element 3.
                        errors.noteEdit(path)
                        val rest = elements.filterIndexed { j, _ -> j != i }
                        if (rest.isEmpty() && !required) omit() else emit(rest)
                    }
                }
            }
            fieldErrors(elementPath, elementMessages)
            renderObject(elementType, element.toJsonMapOrEmpty(), childSeen, elementEditable, elementPath, errors, { newElement ->
                emit(elements.mapIndexed { j, old -> if (j == i) newElement else old })
            }, opts)
        }
    }
    if (editable) {
        addRow(name, prop.valueType, elements.size, copy) {
            errors.noteEdit(path)
            emit(elements + listOf<Any?>(mapOf<String, Any?>()))
        }
    } else if (elements.isEmpty()) {
        p {
            className = ClassName("type-hint")
            +"(none)"
        }
    }
}

/**
 * A list of objects edited as a grid (issue #1953, [ListGrid]), or shown as a table ([ListTableValue]): its rows are the
 * field's value, emitted on every change -- an empty list dropped unless the field is required, as the sections drop
 * it. A failure at the list itself shows with the field; one below it, in the grid's own list of problems.
 */
internal fun ChildrenBuilder.renderGridList(
    name: String,
    prop: SchProperty,
    required: Boolean,
    value: Any?,
    editable: Boolean,
    path: String,
    errors: FieldErrors,
    emit: (Any?) -> Unit,
    omit: () -> Unit,
    opts: FormOpts,
    copy: LayoutCopy?,
) {
    val messages = errors.messagesAt(path)
    val items = value.toJsonListOrEmpty()
    fieldFrame(name, prop, required, path, messages, opts, copy, value = value, editable = editable) {
        if (!editable) {
            if (items.isEmpty()) {
                span { className = ClassName("type-hint"); +"(none)" }
            } else {
                ListTableValue { type = prop.valueType; this.items = items; this.name = name }
            }
            return@fieldFrame
        }
        ListGrid {
            type = prop.valueType
            this.items = items
            this.path = path
            label = fieldLabel(name, prop, opts, copy)
            describedBy = messages.ifEmpty { null }?.let { fieldErrorsId(path) }
            failures = errors.failuresUnder(path)
            onItems = { list ->
                errors.noteEdit(path)
                if (list.isEmpty() && !required) omit() else emit(list)
                errors.noteCommit(path)
            }
        }
    }
}

/**
 * A list of scalars — a growing column of single-value widgets, each with its own remove and an "add" at the
 * end. It emits a real list, which is what an array field's type actually requires.
 *
 * The single comma-separated text box this replaces emitted a *String*, and an array type does not coerce from
 * one (`allowCoerce` defaults on only for numeric and date formats), so every entry failed validation as a
 * plain type mismatch — the field could be described but never filled in.
 */
internal fun ChildrenBuilder.renderScalarList(
    name: String,
    prop: SchProperty,
    required: Boolean,
    value: Any?,
    elementType: SchType?,
    path: String,
    errors: FieldErrors,
    emit: (Any?) -> Unit,
    omit: () -> Unit,
    opts: FormOpts,
    copy: LayoutCopy? = null,
) {
    val elements = value.toJsonListOrEmpty()
    val messages = errors.messagesAt(path)
    // A list of users a caller may not change is drawn as it stands (issue #1937): no add, no remove.
    val fixed = !listChangeable(elementType, opts)
    // A list of files uploads from its field (issue #1938): the picker under its label, as a single file field has it,
    // each file an entry once uploaded, and no + Add, whose empty entry held nothing until a file was picked in it.
    if (!fixed && uploadsFromField(elementType)) {
        renderFileList(name, prop, required, elements, path, errors, emit, omit, opts, copy)
        return
    }
    fieldFrame(name, prop, required, path, messages, opts, copy, value = value)
    // What each remove button names its entry by on a friendly form (issue #1714), numbered apart when they read alike.
    val removeLabels = if (opts.friendly) distinctHeadings(elements.indices.map { entryHeading(entryLabelFor(copy, opts), it) }) else null

    // A list of files keys each element by its file (issue #1840), so a field's upload stays with its file when one
    // above it is removed; any other list keeps its place, since a text element's key would change as it is typed.
    val fileKeys = if (elementType?.isDataFile() == true) elementKeys(elements) else null
    elements.forEachIndexed { i, element ->
        val elementPath = indexPath(path, i)
        val elementMessages = errors.messagesAt(elementPath).map { it.called(fieldLabel(name, prop, opts, copy)) }
        fun replace(newValue: Any?) {
            errors.noteEdit(elementPath)
            emit(elements.mapIndexed { j, old -> if (j == i) newValue else old })
        }
        div {
            fileKeys?.let { key = it[i].unsafeCast<react.Key>() }
            id = ElementId(fieldRowId(elementPath))
            tabIndex = -1
            className = ClassName("${rowClass(elementMessages)} nested")
            // An untyped array declares nothing about its elements, so there is no widget to dispatch on:
            // a plain text box, whose value the validator leaves alone for want of an item type.
            //
            // An element is a slot that exists, so `required = true`: there is no absent state to express
            // inside a list (removing an element is the remove control's job), which is what a boolean
            // element asks about (issue #261).
            if (elementType != null) {
                widget(
                    elementType, element, required = true, editable = true, opts = opts,
                    zoneNoteId = fieldZoneNoteId(elementPath), commit = { errors.noteCommit(elementPath) },
                ) { replace(it) }
            } else {
                Input {
                    this.value = displayValue(element)
                    placeholder = "value"
                    onChange = { e -> replace(e.target.value as String) }
                }
            }
            if (!fixed) {
                removeControl(removeLabels?.get(i) ?: "$name $i") {
                    // Against the list, since removing re-indexes what follows (see renderObjectList).
                    errors.noteEdit(path)
                    val rest = elements.filterIndexed { j, _ -> j != i }
                    if (rest.isEmpty() && !required) omit() else emit(rest)
                }
            }
        }
        fieldErrors(elementPath, elementMessages)
    }
    if (fixed) return
    addRow(name, prop.valueType, elements.size, copy) {
        errors.noteEdit(path)
        emit(elements + listOf<Any?>(""))
    }
}

/**
 * Whether a list of [elementType] uploads from its field (issue #1938): its items are files and nothing else -- not a
 * table, which a form edits as a grid rather than uploads. Recognized from the schema, so every such list behaves alike.
 */
internal fun uploadsFromField(elementType: SchType?): Boolean = elementType?.isDataFile() == true && elementType.fileRowType == null

/**
 * A list of files, edited (issue #1938): the field's picker ([DataFileListField]) under its label, then each file it holds
 * with its ✕. A file is added once its upload is done, so the list holds only finished files; removing the last drops the
 * field unless it is required, as any list does.
 */
private fun ChildrenBuilder.renderFileList(
    name: String,
    prop: SchProperty,
    required: Boolean,
    elements: List<Any?>,
    path: String,
    errors: FieldErrors,
    emit: (Any?) -> Unit,
    omit: () -> Unit,
    opts: FormOpts,
    copy: LayoutCopy?,
) {
    val messages = errors.messagesAt(path)
    val label = fieldLabel(name, prop, opts, copy)
    fieldFrame(name, prop, required, path, messages, opts, copy, value = elements) {
        DataFileListField {
            type = prop.valueType
            this.elements = elements
            this.label = label
            describedBy = messages.ifEmpty { null }?.let { fieldErrorsId(path) }
            onEmit = { list ->
                errors.noteEdit(path)
                emit(list)
            }
            onCommit = { errors.noteCommit(path) }
        }
    }
    val removeLabels = if (opts.friendly) distinctHeadings(elements.indices.map { entryHeading(entryLabelFor(copy, opts), it) }) else null
    val keys = elementKeys(elements)
    elements.forEachIndexed { i, element ->
        val elementPath = indexPath(path, i)
        val elementMessages = errors.messagesAt(elementPath).map { it.called(label) }
        div {
            key = keys[i].unsafeCast<react.Key>()
            id = ElementId(fieldRowId(elementPath))
            tabIndex = -1
            className = ClassName("${rowClass(elementMessages)} nested")
            val fileId = element.toOptStr()?.ifEmpty { null }
            if (fileId != null) {
                DataFileValue { this.fileId = fileId }
            } else {
                span { className = ClassName("type-hint"); +"(no file)" }
            }
            removeControl(removeLabels?.get(i) ?: "$name $i") {
                errors.noteEdit(path)
                val rest = elements.filterIndexed { j, _ -> j != i }
                if (rest.isEmpty() && !required) omit() else emit(rest)
            }
        }
        fieldErrors(elementPath, elementMessages)
    }
}

/**
 * Whether a list of [elementType] may gain and lose entries on a form drawn with [opts]: always, but for a list of users
 * on a form whose caller may not set one (issue #1937). Pure, and covered under `jsNodeTest`.
 */
internal fun listChangeable(elementType: SchType?, opts: FormOpts): Boolean = elementType?.isUser() != true || opts.setsUsers

/** What a list field's entries are headed with on a friendly form (issue #1714): its layout's `entryLabel`, else the form's. */
internal fun entryLabelFor(copy: LayoutCopy?, opts: FormOpts): String = copy?.entry?.entryLabel ?: opts.entryLabel

/**
 * The row after a list's last entry (issue #1938): its "add" control while the list takes another ([listTakesMore]),
 * and how many it holds against its maximum once it has any ([listCountText]) -- at the maximum, that alone. A list of
 * [vt] holding [count] entries.
 */
private fun ChildrenBuilder.addRow(name: String, vt: SchType, count: Int, copy: LayoutCopy?, onAdd: () -> Unit) {
    val max = listMax(vt)
    val takesMore = listTakesMore(max, count)
    val counted = listCountText(max, count)
    if (!takesMore && counted == null) return
    div {
        className = ClassName("row")
        if (takesMore) addControl(name, addButtonLabel(copy?.entry?.entryLabel, count), onAdd)
        counted?.let { span { className = ClassName("type-hint list-count"); +it } }
    }
}

/**
 * The "add" affordance. Without a layout's `entryLabel` it carries only the verb: it sits inside the block of the field
 * it adds to, so position supplies the noun -- which also keeps the engine generic, since deriving a singular noun from a
 * field name ("contacts" -> "contact") is a guess that eventually produces nonsense. A layout's `entryLabel` is no guess,
 * so [label] names the next entry by it where there is one ([addButtonLabel]). [what] names the field for assistive
 * technology, where that surrounding context is not available.
 */
internal fun ChildrenBuilder.addControl(what: String, label: String = "+ Add", onAdd: () -> Unit) {
    Button {
        type = "link"
        size = "small"
        onClick = onAdd
        asDynamic()["aria-label"] = if (label.startsWith("+")) "Add $what" else label
        +label
    }
}

internal fun ChildrenBuilder.removeControl(what: String, onRemove: () -> Unit) {
    Button {
        type = "link"
        size = "small"
        danger = true
        onClick = onRemove
        asDynamic()["aria-label"] = "Remove $what"
        +"✕"
    }
}
