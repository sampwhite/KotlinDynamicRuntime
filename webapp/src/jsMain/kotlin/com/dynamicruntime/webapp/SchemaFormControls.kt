package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SFMT
import com.dynamicruntime.common.schema.SchLayoutField
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.choiceText
import com.dynamicruntime.common.schema.defaultLongTextLines
import com.dynamicruntime.common.schema.hideGatedFields
import com.dynamicruntime.common.schema.isBinaryFormat
import com.dynamicruntime.common.schema.isDataFile
import com.dynamicruntime.common.schema.isDataTable
import com.dynamicruntime.common.schema.isDateFormat
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonStr
import com.dynamicruntime.common.util.toOptBool
import react.ChildrenBuilder
import react.ComponentType
import react.FC
import react.Props
import react.dom.html.ReactHTML.input
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.textarea
import react.useState
import web.cssom.ClassName
import web.html.InputType

/**
 * The input control an editable field draws, decided purely from its schema. Extracted from [widget] (issue
 * #781) so the mapping — the most consequential presentation rule in the form — is a pure function a
 * `jsNodeTest` pins, rather than logic only a browser exercises; [widget] switches its antd construction on the
 * result, so the test and the render cannot drift. A non-editable field is [ReadOnly] whatever its type.
 */
enum class ControlKind {
    /** Not editable: the read-only view renders the value, not a control. */
    ReadOnly,

    /** An array of closed choices — antd `Select` in `multiple` mode. */
    MultiSelect,

    /** An array of open choices — antd `Select` in `tags` mode (pick several, or add your own; issue #418). */
    MultiSelectOpen,

    /** A single open choice — the `OpenChoiceField` (`AutoComplete`): the list suggests, anything else passes. */
    OpenChoice,

    /** A single closed choice — antd `Select`. */
    Choice,

    /** A two-state boolean — a checkbox (issue #261); see [booleanIsTwoState] / [checkboxDraw]. */
    Checkbox,

    /** A boolean with a reachable third (absent) state — a `Select` over `true`/`false` with `allowClear`. */
    TristateBoolean,

    /** A day-only date (`format: "date"`) — a `DatePicker`. */
    Date,

    /** A date-time (`format: "date-time"`) — a `DatePicker` with `showTime`. */
    DateTime,

    /** File content (`format: "binary"`) — a native file input. */
    File,

    /** A file in a form's data (`format: "gedra-file"`, issue #1840) — the [DataFileField]: uploaded, then its id held. */
    DataFile,

    /** A user of the client (`format: "gedra-user"`, issue #1937) — the [UserField]: picked by name, their id held. */
    User,

    /**
     * A table field (issues #1884, #1885): a file holding a CSV table. Read-only it is drawn as its table
     * ([DataTableValue]); edited, as a [DataGrid] saved with its form.
     */
    DataTable,

    /** A free-form object with no declared properties — the `JsonObjectField` map editor (issue #251). */
    JsonMap,

    /** string / integer / number / unknown — a text `Input`, coerced by the kernel validator on submit. */
    Text,

    /** Plain text the schema marks long (issue #1550, `g-longText`) — antd's `TextArea`, as many lines as the layout says. */
    LongText,
}

/**
 * Which [ControlKind] a field draws, from its schema [vt], whether it is [required], and whether it is
 * [editable] (issue #781). Pure over the kernel [SchType] — the branch order mirrors the historical `widget`
 * `when`: options win over the base type, an open list is its own kind, a two-state boolean is a checkbox and a
 * three-state one a select, then the string formats, a property-less object is a JSON map, everything else text.
 */
fun controlKind(vt: SchType, required: Boolean, editable: Boolean): ControlKind = when {
    !editable -> ControlKind.ReadOnly
    // Multi-select: an array of choices. An open element type accepts a value that is not offered, so it takes
    // `tags` mode rather than a separate component (a multi-select is already a list, so one more is a mode).
    vt.jsonType == SCT.array && vt.itemType?.options != null ->
        if (vt.itemType?.openOptions == true) ControlKind.MultiSelectOpen else ControlKind.MultiSelect
    vt.options != null && vt.openOptions -> ControlKind.OpenChoice
    vt.options != null -> ControlKind.Choice
    vt.jsonType == SCT.boolean && booleanIsTwoState(vt, required) -> ControlKind.Checkbox
    vt.jsonType == SCT.boolean -> ControlKind.TristateBoolean
    vt.jsonType == SCT.string && isDateFormat(vt.format) ->
        if (vt.format == SFMT.date) ControlKind.Date else ControlKind.DateTime
    vt.jsonType == SCT.string && isBinaryFormat(vt.format) -> ControlKind.File
    vt.jsonType == SCT.string && vt.isDataTable() -> ControlKind.DataTable
    vt.jsonType == SCT.string && vt.isDataFile() -> ControlKind.DataFile
    vt.jsonType == SCT.string && vt.isUser() -> ControlKind.User
    vt.jsonType == SCT.kObject -> ControlKind.JsonMap
    // Long text is the layout's word on plain text (issue #1118); on anything else the boot check refuses it.
    vt.longText -> ControlKind.LongText
    // string / integer / number / unknown. Lists do not arrive here in edit mode -- a list of choices is the
    // multi-select above, and any other list is a growing column of these widgets (renderScalarList).
    else -> ControlKind.Text
}

/**
 * A field's value cell. In read-only mode ([editable] false — the response view and the read-only input view)
 * it is plain text: the value, annotated with the field's type in words, with no form control. In edit mode it
 * is the control appropriate to the field's kind, reporting changes through [emit].
 *
 * [required] is the parent object's statement about this field, not part of [vt] — only the boolean branch
 * consults it, to decide whether absence is a state the control has to be able to express.
 *
 * [commit] says the user has finished with the field (issue #718). Which moment that is depends on the control:
 * a text box settles on **blur** (the value changes per keystroke, and none of those is an answer), while a
 * choice, a checkbox, a date or a file settle on the **selection** -- picking is finishing -- so those call it
 * right after they emit. A caller that does not care leaves it as the no-op.
 */
/**
 * The minimum width of a form's choice controls -- a dropdown, a multi-select, an open choice, the three-state boolean,
 * a union's branch picker -- in [SchemaForm] and in the hand-built forms laid out a field to a line (the Users editor,
 * the register form's placement), so a choice reads the same wherever a form asks for it. Wide enough that a label such as `Acme (sandbox) (acme:sandbox)` usually shows whole, in the
 * box and in its popup, which antd sizes to the box; capped at the container (`min(..., 100%)`), so on a narrow screen
 * the control fits rather than pushing the page wide. Was 200px, which cut ordinary labels short.
 */
internal fun choiceStyle(): dynamic = js("({ minWidth: 'min(300px, 100%)' })")

internal fun ChildrenBuilder.widget(
    vt: SchType, value: Any?, required: Boolean, editable: Boolean, describedBy: String? = null,
    presentation: String? = vt.presentation, opts: FormOpts = FormOpts(),
    /** The choices a form's layout offers in place of the schema's (issue #1022, `formChoiceList`). */
    choices: List<SchOption>? = null,
    /** The id a date-time field's zone note takes, so the picker is described by it (issue #1235). */
    zoneNoteId: String? = null,
    /** How many lines a long text field's box starts with on this form (issue #1550, [SchLayoutField.lines]). */
    lines: Int? = null,
    /** The field's path in its form's values: where a data grid's saved file is set (issue #1885). */
    path: String = "",
    /** What the field is called on this form, for a grid's problem that stops a save. */
    label: String? = null,
    commit: () -> Unit = {},
    emit: (Any?) -> Unit,
) {
    val kind = controlKind(vt, required, editable)
    when (kind) {
        ControlKind.ReadOnly -> readOnlyValue(vt, value, presentation, opts, choices ?: vt.options)
        ControlKind.MultiSelect, ControlKind.MultiSelectOpen -> Select {
            mode = if (kind == ControlKind.MultiSelectOpen) "tags" else "multiple"
            // An object's choices, when they follow another of its fields (issue #2169).
            options = optionsToJs(choices ?: vt.itemType?.options.orEmpty())
            this.value = value.toJsonListOfStrings().toTypedArray()
            placeholder = "(choose)"
            style = choiceStyle()
            onChange = { v -> emit(jsToList(v)); commit() }
            markInvalid(asDynamic(), describedBy)
        }
        ControlKind.OpenChoice -> OpenChoiceField {
            // Qualified, because the enclosing function's own `value` / `describedBy` parameters shadow the
            // props of the same name inside this block.
            this.options = choices ?: vt.options.orEmpty()
            this.value = choiceText(value)
            this.describedBy = describedBy
            this.onEmit = { v -> emit(v) }
            this.onCommit = commit
        }
        ControlKind.Choice -> Select {
            options = optionsToJs(choices ?: vt.options.orEmpty())
            // A number's choice by its text (issue #2169); what is picked goes back as text, which a number field reads.
            this.value = choiceText(value)
            placeholder = "(choose)"
            allowClear = true
            style = choiceStyle()
            onChange = { v -> emit(v as? String); commit() }
            markInvalid(asDynamic(), describedBy)
        }
        ControlKind.Checkbox -> Checkbox {
            val draw = checkboxDraw(vt, value)
            checked = draw == CheckDraw.on
            indeterminate = draw == CheckDraw.unanswered
            onChange = { e -> emit(e.target.checked as Boolean); commit() }
            markInvalid(asDynamic(), describedBy)
        }
        // The three-state boolean reads Yes / No on a form people fill in, and the wire values where the form documents
        // the payload, as the catalog labels a field with its key (issue #1438). Its values are the wire's either way.
        ControlKind.TristateBoolean -> Select {
            options = optionsToJs(if (opts.friendly) friendlyBooleanOptions else booleanOptions)
            this.value = value?.toString()
            placeholder = "(choose)"
            allowClear = true
            style = choiceStyle()
            // A real Boolean, never the option's string: `allowCoerce` defaults **off** for a boolean, so
            // "true" against a boolean type is a plain wrongType failure. Cleared emits null, which
            // `emptyIsAbsent` reads as absent -- the coerced payload drops the key rather than sending null.
            onChange = { v -> emit((v as? String)?.toOptBool()); commit() }
            markInvalid(asDynamic(), describedBy)
        }
        // Date field. Bound like every other widget, which it previously was not: with no `value`, antd's
        // picker is uncontrolled, so a date the form already held -- from a restored link, or a payload loaded
        // through the request-JSON panel -- never appeared in the field. The conversions are antd's terms, not
        // ours: it speaks Dayjs where the schema says string.
        ControlKind.Date -> DatePicker {
            this.value = value?.toString()?.takeIf { it.isNotBlank() }?.let { dayjs(it) }?.takeIf { it.isValid() }
            // A day emits the day text, which has no zone. Cleared emits null, which reads as absent (issue #187).
            onChange = { date, dateString ->
                emit(if (date == null) null else dateString)
                commit()
            }
            markInvalid(asDynamic(), describedBy)
        }
        // A moment is entered in the client's zone, as it is shown (issue #1235): the picker holds the wall clock
        // there, and what is picked is read there, emitted as ISO-8601 in UTC -- the shape the kernel parses and
        // writes back. The zone is named beside it.
        ControlKind.DateTime -> {
            val zone = entryZone()
            DatePicker {
                this.value = zonedPickerValue(value?.toString(), zone)
                // The time is picked too: without it the widget returns only a day, and touching a bound full
                // timestamp would quietly drop its time.
                showTime = true
                showNow = false
                onChange = { date, _ ->
                    emit(zonedPickerIso(date, zone))
                    commit()
                }
                markInvalid(asDynamic(), describedBy)
                // The zone is part of what the time means, so it is read out with the field, beside any failure.
                listOfNotNull(describedBy, zoneNoteId).ifEmpty { null }
                    ?.let { asDynamic()["aria-describedby"] = it.joinToString(" ") }
            }
            span {
                zoneNoteId?.let { asDynamic()["id"] = it }
                className = ClassName("type-hint entry-zone")
                +entryZoneNote(zone)
            }
        }
        // File content (OpenAPI's `type: string, format: binary`): a file picker. What it emits is the
        // browser's own File object, not text -- which is exactly why the kernel validator leaves a binary
        // field's value alone rather than coercing it, and why SchemaCatalogApi sends this endpoint as
        // multipart/form-data rather than JSON. A plain <input type="file"> rather than antd's Upload: that
        // component wants to own the upload itself, which is the runtime's job here.
        ControlKind.File -> input {
            // `type` is web.html.InputType, an external value over the HTML attribute string; "file" is that
            // attribute's value, cast rather than spelled through the wrapper's own constant, so this does not
            // ride on which of them the current kotlin-wrappers exposes.
            type = "file".unsafeCast<InputType>()
            onChange = { e ->
                val files = e.target.asDynamic().files
                emit(if (files != null && (files.length as Int) > 0) files[0] else null)
                commit()
            }
            markInvalid(asDynamic(), describedBy)
        }
        // A table field (issue #1885): its rows edited in a grid, saved with the form as a new file.
        ControlKind.DataTable -> DataGrid {
            type = vt
            this.value = value?.toString()?.ifEmpty { null }
            this.path = path
            this.label = label ?: vt.title
            this.describedBy = describedBy
            onEmit = { id -> emit(id) }
            onCommit = commit
        }
        // A file in a form's data (issue #1840): uploaded by the field itself, which emits the file's id once it is ready.
        ControlKind.DataFile -> DataFileField {
            type = vt
            this.value = value?.toString()?.ifEmpty { null }
            this.describedBy = describedBy
            onEmit = { id -> emit(id) }
            onCommit = commit
        }
        // A user of the client (issue #1937): picked by name by whoever may set it, else shown by name.
        ControlKind.User -> UserField {
            type = vt
            this.value = value?.toString()?.ifEmpty { null }
            this.describedBy = describedBy
            onEmit = { id -> emit(id) }
            onCommit = commit
        }
        ControlKind.JsonMap -> JsonObjectField {
            // One control over a whole object -- a map among them (issue #1055) -- has no box per field to leave
            // undrawn, so the fields a gate hides from this caller are left out of what it is handed. A write
            // keeps a gated field that is absent as it was stored, so the round trip is the hidden box's.
            this.value = hideGatedFields(vt, value, opts.gateAllows)
            this.describedBy = describedBy
            this.onEmit = emit
            this.onCommit = commit
        }
        ControlKind.Text -> Input {
            this.value = displayValue(value)
            placeholder = typeHint(vt)
            onChange = { e -> emit(e.target.value as String) }
            onBlur = { commit() }
            markInvalid(asDynamic(), describedBy)
        }
        // At least the layout's lines, fitted to the text, and dragged taller (issue #1550).
        ControlKind.LongText -> TextArea {
            this.value = displayValue(value)
            val start = lines ?: defaultLongTextLines
            asDynamic()["rows"] = fittedRows(displayValue(value), start, maxOf(start, longTextFitLines))
            onChange = { e -> emit(e.target.value as String) }
            onBlur = { commit() }
            markInvalid(asDynamic(), describedBy)
        }
    }
}

/**
 * How many rows a text area shows for [text] (issue #1550): its lines, held between [min] and [max]. A line longer than
 * [charsPerLine] counts as the lines it wraps to, as an estimate, since the box's width is not known here: so a long
 * paragraph typed without a break still grows the box. In place of antd's
 * `autoSize`, which sets the height inline on every keystroke and forbids a drag (`resize: none`): rows change the
 * height only until a person drags the box, after which the browser keeps the height they chose. Every antd text area
 * in the app is sized this way, and every text area resizes vertically (`app.css`).
 */
fun fittedRows(text: String, min: Int, max: Int, charsPerLine: Int = 80): Int =
    text.split('\n').sumOf { line -> maxOf(1, (line.length + charsPerLine - 1) / charsPerLine) }.coerceIn(min, maxOf(min, max))

/** The most rows a long text field grows to as text is typed, before the reader drags it taller (issue #1550). */
const val longTextFitLines = 12

/** antd's multi-line text input, `Input.TextArea`: not a named export of its own, so reached through [Input]. */
val TextArea: ComponentType<InputProps> = Input.asDynamic().TextArea.unsafeCast<ComponentType<InputProps>>()

/** The two choices a three-state boolean offers. The wire values, verbatim — see the widget's note on labels. */
private val booleanOptions = listOf(SchOption("true", "true"), SchOption("false", "false"))
/** As a listing's cells and a report's say them (the kernel's `yesNoText`). */
internal val friendlyBooleanOptions = listOf(SchOption("true", "Yes"), SchOption("false", "No"))

/**
 * Whether a boolean field has only **two** reachable states, so a checkbox can express it (issue #261).
 *
 * A boolean value has three: `true`, `false`, and absent — and `emptyIsAbsent` defaults **true** for scalars,
 * booleans included, so an absent boolean is "not supplied" rather than `false`. On an update endpoint that is
 * the difference between *leave this alone* and *set it off*, and a two-state control cannot say which: an
 * untouched box is indistinguishable from a deliberate `false`, emitting `false` at all takes toggling on and
 * back off, and nothing gets back to absent.
 *
 * The third state collapses in exactly two cases, which is what this asks:
 *
 * - a **`default`** — the validator injects it for a missing required property, and a declared default is what
 *   absent means in any case, so absent is not an outcome of its own; or
 * - **`required`** — absent is invalid, so only `true` and `false` are reachable *outcomes*. Note the word:
 *   the form can still be holding absent, and for a while it always is. Which control to give the field and
 *   what that control should draw are separate questions, and answering only the first is what left the bug
 *   in #322 — see [checkboxDraw] for the second.
 *
 * Pure, and deliberately so: [SchType] plus the `required` its parent object declares (which lives in the
 * parent's `required` set, not on the property), decided in one place and covered without a browser.
 */
fun booleanIsTwoState(vt: SchType, required: Boolean): Boolean = required || vt.default != null

/**
 * What a boolean checkbox draws: on, off, or **no answer yet** (issue #322).
 *
 * A third entry on a control [booleanIsTwoState] just called two-state is not a contradiction — it is the
 * distinction that rule elides. Absent is invalid for a *required* field, which is what makes `true` and
 * `false` the only two **outcomes**; but it is an entirely ordinary thing for the form to be *holding*, and it
 * is the state a freshly chosen union branch or a newly admitted conditional field starts in. Drawing that as
 * an unticked box asserted an answer the form did not have, and the payload then said nothing: the checkbox
 * looked filled in, a conditional watching it stayed shut, and Run came back 400 on a field the screen showed
 * as decided. Toggling on and back off — the same gesture #261 removed for optional booleans — was the only
 * way to turn absent into a real `false`.
 *
 * So the three cases, in the order they are asked:
 *
 * - a value the form **holds** draws itself, and anything not `true` draws off. A non-boolean pasted through
 *   the request-JSON panel lands here rather than in [CheckDraw.unanswered]: it is present, it is wrong, and
 *   the validator's `wrongType` against it is the honest complaint, not a claim that the field is empty;
 * - **absent with a `default`** draws the default, which is what absent means where one is declared — a
 *   `default: true` field drawn unticked would report the opposite of what it sends;
 * - absent with nothing to stand in for it is [CheckDraw.unanswered]. By [booleanIsTwoState] this reaches the
 *   checkbox only for a required field, which is exactly the field where the missing answer matters.
 *
 * The mixed state is deliberately not *emitted* — nothing seeds a value the user did not enter. The form shows
 * what it holds; the schema's `required` says an answer is owed; validation says so again by name.
 */
fun checkboxDraw(vt: SchType, value: Any?): CheckDraw = when {
    value != null -> if (value == true) CheckDraw.on else CheckDraw.off
    vt.default != null -> if (vt.default == true) CheckDraw.on else CheckDraw.off
    else -> CheckDraw.unanswered
}

/** The three states a boolean checkbox can be drawn in — see [checkboxDraw]. */
@Suppress("EnumEntryName")
enum class CheckDraw { on, off, unanswered }

/** What an open choice field needs: its suggestions, the value held, where to point a screen reader, how to emit. */
external interface OpenChoiceFieldProps : Props {
    var options: List<SchOption>
    var value: String?
    var describedBy: String?
    var onEmit: (String?) -> Unit
    /** The field settled (issue #718): a suggestion picked, or the box left after typing. See `widget`. */
    var onCommit: (() -> Unit)?
}

/**
 * A choice field whose list does not bound the value (issue #418): pick a suggestion, or type something else.
 *
 * The control is antd's `AutoComplete`, which is `Select` in combobox mode -- so the difference from the
 * closed dropdown beside it is real but small, and costs no new dependency.
 *
 * **`filterOption = false` is the load-bearing line, and it is deliberate rather than a default.** A combobox
 * normally filters its popup by what is in the box -- which for a *short* list is the wrong behavior twice
 * over. Once a value is chosen, what is in the box *is* that value, so reopening would offer only the option
 * already showing and the rest of a five-item list would be unreachable without clearing the field first. And
 * while free text is being typed, the suggestions vanish one keystroke in, exactly when a reminder of what is
 * on offer is most useful. Turning filtering off means the whole list is visible whenever the popup is,
 * which is what somebody who does not yet know what is there needs.
 *
 * It is not the permanent answer for a **long** list, where narrowing is the only way to find anything. When
 * one appears, note that in antd 6 `filterOption` is no longer a top-level `AutoComplete` prop -- it moved
 * under `showSearch`, and a function passed at the top level is silently ignored rather than rejected. That
 * cost an afternoon: several filtering rules were written, and the reason none of them appeared to work was
 * that none of them was ever called.
 *
 * Filtering matches the **label**, so a friendly label stays searchable while a terser value is stored. What
 * lands in the box on selection is antd's decision and is the option's *value* -- deliberately accepted
 * rather than worked around: a free-entry value has to be something a person could plausibly have typed, so a
 * list whose labels stray far from its values is the thing to reconsider, not the widget.
 */
val OpenChoiceField = FC<OpenChoiceFieldProps> { props ->
    AutoComplete {
        options = optionsToJs(props.options)
        value = props.value
        placeholder = "(choose or type)"
        allowClear = true
        style = choiceStyle()
        // Show every suggestion whatever is typed; see the class note.
        filterOption = false
        onChange = { v ->
            // Cleared emits null rather than "", so `emptyIsAbsent` reads it as absent and the coerced
            // payload drops the key -- the same contract the closed dropdown's `allowClear` has.
            props.onEmit((v as? String)?.ifEmpty { null })
        }
        // A typed value is the field's value while it is typed, so the box settles on blur like a text box;
        // a pick closes the popup and blurs too, so one hook covers both ways of answering.
        onBlur = { props.onCommit?.invoke() }
        markInvalid(asDynamic(), props.describedBy)
    }
}

/** What a free-form map field needs: the value it holds, where to point a screen reader, and how to emit. */
external interface JsonObjectFieldProps : Props {
    var value: Any?
    var describedBy: String?
    var onEmit: (Any?) -> Unit
    /** The field settled (issue #718): the blur that parses the text is also where the value is final. */
    var onCommit: (() -> Unit)?
}

/**
 * Edits a free-form map — an object type with no declared properties — as raw JSON (issue #251).
 *
 * It follows the request-JSON panel's idiom deliberately, down to the `json-edit` class, because the two are
 * the same act at different scales: **text is not parsed per keystroke**. Splicing JSON by hand is rarely one
 * keystroke's worth of change, so a half-finished edit is a normal state rather than an error, and
 * reformatting under the caret while someone types is worse than waiting. **Blur** is where the text is asked
 * to be JSON — and clicking Validate or Run blurs first, so nothing reaches the kernel without passing here.
 *
 * Note what this component does *not* hold: the text. While someone types, the form's own value **is** the
 * text, because an unparseable edit emits the raw string (see [parseJsonField]). That leaves one piece of
 * state — the message from the last parse — and sidesteps the usual controlled-editor problem of re-syncing
 * local text against a value that arrived from somewhere else, which here happens twice: "Apply to form" from
 * the request panel, and the values restored from the URL after the first render.
 */
val JsonObjectField = FC<JsonObjectFieldProps> { props ->
    var parseError by useState<String?>(null)
    textarea {
        className = ClassName("code json-edit json-field")
        value = jsonFieldText(props.value)
        spellCheck = false
        placeholder = "{ }"
        onChange = { e ->
            // Typing says nothing about whether the text is JSON yet; it only stops claiming the last answer.
            parseError = null
            props.onEmit(e.target.value)
        }
        onBlur = {
            val parsed = parseJsonField(jsonFieldText(props.value))
            parseError = parsed.error
            props.onEmit(parsed.value)
            props.onCommit?.invoke()
        }
        markInvalid(asDynamic(), props.describedBy)
    }
    // Rendered with the same class the kernel's own failures use, and for the same field: someone correcting
    // a map should not have to learn that two different things can complain about it.
    parseError?.let { message ->
        p {
            className = ClassName("field-error")
            +message
        }
    }
}

/**
 * The text a free-form map field shows for [value].
 *
 * A `String` passes through untouched — that is text someone is part way through typing, and reformatting it
 * under the caret is exactly what makes an editor unusable. Anything else is a value the form genuinely
 * holds, so it is shown as pretty JSON.
 */
fun jsonFieldText(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    else -> value.toJsonStr()
}

/** What a free-form map field's text parsed to: the [value] to hold, and the [error] to show when it will not. */
class JsonFieldParse(val value: Any?, val error: String?)

/**
 * Accepts the text of a free-form map field.
 *
 * On success the parsed map becomes the field's value. On failure **the text itself does**, deliberately: the
 * form then holds exactly what is on screen, so the request-JSON panel cannot show something the field
 * contradicts, and the kernel reports its own `wrongType` against the same path when Validate runs. The
 * message here is the immediate half of that — it names the offending line and column, which "this must be of
 * type 'object'" cannot.
 *
 * Blank means **absent** rather than an empty map: clearing a field is how someone removes an optional value,
 * and `{}` stays available to anyone who means it.
 */
fun parseJsonField(text: String): JsonFieldParse {
    if (text.isBlank()) {
        return JsonFieldParse(null, null)
    }
    val parse = parseRawPayload(text, "value")
    return JsonFieldParse(parse.values ?: text, parse.error)
}
