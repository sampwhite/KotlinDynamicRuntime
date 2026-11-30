@file:JsModule("antd")
@file:JsNonModule

package com.dynamicruntime.webapp

import react.ComponentType
import react.Props
import react.PropsWithChildren

/**
 * Handwritten Kotlin bindings for a few Ant Design components.
 *
 * `@file:JsModule("antd")` maps every top-level `external val` in this file to a
 * named export of the `antd` npm package (so `Button` here is antd's `Button`).
 * There are no official kotlin-wrappers for antd and the old TS→Kotlin generator
 * (Dukat) is discontinued, so we declare only the props we actually use. The antd library
 * ignores unknown/absent props, so these thin interfaces are safe to grow later.
 *
 * Each component is a [ComponentType], i.e., a React `ElementType`, so it plugs
 * straight into the kotlin-react builder DSL: `Button { type = "primary"; +"Go" }`.
 */

/**
 * antd's `theme` export, whose `darkAlgorithm` is the dark token set handed to [ConfigProvider]. antd v5 has
 * no stylesheet to swap: it derives every component's colors from these tokens at runtime. Opaque functions
 * we only pass straight back to antd, so `dynamic` (as with [SelectProps.style]).
 */
external val theme: dynamic

external interface ConfigProviderProps : PropsWithChildren {
    /** A theme config object, e.g. `js("({})")` with `algorithm` set to one of [theme]'s algorithms. */
    var theme: dynamic
}

/**
 * antd's app-wide configuration context. Wrapping the tree in one carrying [theme]'s `darkAlgorithm` is what
 * makes antd's controls dark. Without it antd renders its **light** default inside our permanently dark
 * shell, which is legible only by luck: disabled text lands at `rgba(0,0,0,.25)` on a dark card -- 1.44:1,
 * well under WCAG's 4.5:1 -- and inputs come out as white slabs (issue #96).
 */
external val ConfigProvider: ComponentType<ConfigProviderProps>

external interface ButtonProps : PropsWithChildren {
    /** "primary" | "default" | "dashed" | "text" | "link". */
    var type: String?
    /** antd passes a MouseEvent; a zero-arg Kotlin lambda is fine at runtime. */
    var onClick: (() -> Unit)?
    var loading: Boolean?
    var disabled: Boolean?
    /** Renders the button in a red/danger style — used for Delete. */
    var danger: Boolean?
    /** "large" | "middle" | "small". */
    var size: String?
}

external val Button: ComponentType<ButtonProps>

external interface InputProps : PropsWithChildren {
    var value: String?
    var placeholder: String?
    /** HTML input type, e.g. "password" (antd masks it); omit for a normal text input. */
    var type: String?
    var disabled: Boolean?
    /** Shows a clear (×) button once the input has a value. */
    var allowClear: Boolean?
    /** The most characters the browser lets be typed: the HTML `maxlength`, which antd forwards. */
    var maxLength: Int?
    /** antd passes a change event; read `event.target.value`. */
    var onChange: ((event: dynamic) -> Unit)?
    /** Fires when Enter is pressed inside the input. */
    var onPressEnter: ((event: dynamic) -> Unit)?
    /** Fires when the input loses focus -- where a typed value settles (issue #718). */
    var onBlur: ((event: dynamic) -> Unit)?
    /**
     * The HTML `autocomplete` token (`"one-time-code"`, `"new-password"`, `"current-password"`, `"username"`,
     * `"off"`, …). antd forwards unknown props to the underlying `<input>`, so this reaches the browser. It is
     * what stops a password manager from guessing wrong -- see [AC] and the note in [textField].
     */
    var autoComplete: String?

    /**
     * The HTML `autocapitalize` hint a phone keyboard follows (`"none"` for an address, issue #1790,
     * [AC.capitalizeNone]). antd forwards it to the underlying `<input>`, as it does [autoComplete].
     */
    var autoCapitalize: String?

    /**
     * The HTML `inputmode` hint, which keyboard a phone shows (`"email"` for an address, with `@` on its main layer,
     * issue #1790; `"numeric"` for a verification code, issue #1805). Only the keyboard: unlike `type="email"`, it
     * brings no validation of its own.
     */
    var inputMode: String?

    /** Safari's `autocorrect` hint (`"off"` for an address, issue #1790), which antd forwards to the `<input>`. */
    var autoCorrect: String?

    /** Whether the browser marks spelling in the field; false for an address (issue #1790). */
    var spellCheck: Boolean?

    /** Text drawn inside the box before what is typed, and not part of the value: a customer's id prefix (issue #1820). */
    var prefix: String?

    /**
     * React style object. antd's `Input` is `width: 100%`, so inside a flex row it takes whatever the
     * container has left -- which makes its width an accident of the panel rather than a decision, and is why
     * a filter box grew to 816px the moment the panel around it did (issue #462).
     *
     * Set here rather than in `app.css`, and that is not a preference: antd 6 emits its own CSS-in-JS rules
     * with higher specificity and later injection, so a stylesheet selector for an antd control's width is
     * quietly ignored. Tried, and it was. [SelectProps.style] carries its widths for the same reason.
     */
    var style: dynamic
}

external val Input: ComponentType<InputProps>

external interface CheckboxProps : PropsWithChildren {
    var checked: Boolean?
    /**
     * Draws the box as neither on nor off — antd's "mixed" state, a dash instead of a tick. Visual only: it
     * does not change what [checked] reports, and a click still arrives as `checked = true`.
     */
    var indeterminate: Boolean?
    var disabled: Boolean?
    /** antd passes a change event; read `event.target.checked`. */
    var onChange: ((event: dynamic) -> Unit)?
}

external val Checkbox: ComponentType<CheckboxProps>

external interface SelectProps : PropsWithChildren {
    /** Selected value: a `String` for single-select, or an array of strings when [mode] is "multiple". */
    var value: Any?
    /** "multiple" | "tags" for multi-select; leave null/undefined for a single choice. */
    var mode: String?
    /** The choices, as antd `{ label, value }` objects (build with [optionsToJs]). */
    var options: Array<dynamic>?
    var disabled: Boolean?
    var placeholder: String?
    var allowClear: Boolean?
    /** React style object (e.g. `js("({ minWidth: 180 })")`); antd Selects otherwise collapse narrow. */
    var style: dynamic
    /** antd passes the new value (a string, or an array for multi-select). */
    var onChange: ((value: dynamic) -> Unit)?
    /**
     * The id antd puts on the inner `<input>`, and the stem of the popup's ids: the listbox is `<id>_list` and
     * its options `<id>_list_<index>`. That is what makes one particular Select locatable from outside --
     * the reason the choice-widget debug tool sets one on every case.
     */
    var id: String?
    /**
     * Whether the popup is a virtual list (antd's default, `true`). It changes more than scrolling: with it on,
     * the `role="option"` items live in a zero-size accessibility mirror that has **no click handler**, while
     * the visible, clickable items carry no role at all -- so anything that finds an option through the
     * accessibility tree finds the one element that cannot select it. `false` puts the roles and the click
     * handler on the same visible elements. See `DebugChoice` for the measured behavior.
     */
    var virtual: Boolean?
    /**
     * Makes the control a real text input that narrows the popup as you type: `true`, or antd 6's object form
     * (`{ searchValue, onSearch, filterOption }`), where its search settings now live -- rc-select reads the object
     * over the legacy top-level props. A picker that controls its own options passes `filterOption: false` there and
     * builds the list from the search text itself (`TimeZonePicker`, issue #1257).
     */
    var showSearch: dynamic
    /** What the popup says when there are no options to show (antd's default is an empty-box icon and "No data"). */
    var notFoundContent: String?
    /** Fires as the popup opens (`true`) and closes (`false`). antd 6's name; `onDropdownVisibleChange` is deprecated. */
    var onOpenChange: ((open: Boolean) -> Unit)?
    /** `"small"`, `"middle"` (antd's default) or `"large"`. */
    var size: String?
    /**
     * Whether the popup is as wide as the control (antd's default, `true`); `false` lets it size to its options, or a
     * number sets its width in pixels. A narrow control whose options carry a sentence each wants a number.
     */
    var popupMatchSelectWidth: dynamic
}

external val Select: ComponentType<SelectProps>

/**
 * antd's combobox: a text input with a suggestion popup, for a choice list that does not bound the value
 * (issue #418).
 *
 * Internally it *is* [Select] -- antd renders `<Select mode={SECRET_COMBOBOX_MODE_DO_NOT_USE} suffixIcon=
 * {null}>` -- so it costs no new dependency, inherits the same theme tokens, and behaves the same way about
 * keyboard and popup placement. What differs is that the control is a real `<input>`, which is also why it is
 * the one choice widget here that browser automation can drive.
 */
external interface AutoCompleteProps : PropsWithChildren {
    /** The text in the box, which for a free-entry field **is** the value. */
    var value: String?
    /** The suggestions, as antd `{ label, value }` objects (build with [optionsToJs]). */
    var options: Array<dynamic>?
    var disabled: Boolean?
    var placeholder: String?
    var allowClear: Boolean?
    /** React style object; see [SelectProps.style] for why one is needed at all. */
    var style: dynamic
    /** antd passes the text -- typed or the picked option's **value**, never its label. */
    var onChange: ((value: dynamic) -> Unit)?
    /**
     * Fires only when a suggestion is **picked** (not on plain typing), with that option's value. Lets a
     * type-ahead act on a choice -- apply a scope, say -- where [onChange] cannot tell a pick from a keystroke.
     */
    var onSelect: ((value: dynamic) -> Unit)?
    /** Fires when the box loses focus -- a pick closes the popup and blurs too, so this covers both (issue #718). */
    var onBlur: ((event: dynamic) -> Unit)?
    /**
     * A keydown on the inner input, before the popup handles it (antd's `onInputKeyDown`). `AutoComplete` does
     * **not** forward `onPressEnter` the way `Input` does, so this is how a type-ahead restores Enter -- read
     * `event.key`. Paired with [defaultActiveFirstOption] false, an Enter with nothing arrowed-to reaches this
     * as a plain submit rather than committing a suggestion the caller never chose.
     */
    var onInputKeyDown: ((event: dynamic) -> Unit)?
    /**
     * Whether Enter (with no arrowing) commits the first suggestion. antd defaults it true for a Select-like
     * control; a type-ahead over free text wants **false**, so typing an id or email and pressing Enter submits
     * what was typed rather than a suggestion that merely matched a fragment of it.
     */
    var defaultActiveFirstOption: Boolean?
    /**
     * Whether the popup narrows to what has been typed. `false` shows every option always, which is what a
     * short suggestion list wants (see `OpenChoiceField`).
     *
     * **Only the boolean form works here.** In antd 6 a custom filter *function* for `AutoComplete` lives
     * under `showSearch` (`showSearch = { filterOption: … }`), not at the top level; one passed here is
     * ignored without complaint. Left as `dynamic` rather than `Boolean?` so the function form stays
     * reachable when a long list eventually needs it -- but read that note before reaching for it.
     */
    var filterOption: dynamic
    /** The id of the inner `<input>` and the stem of the popup's ids; see [SelectProps.id]. */
    var id: String?
    /** Fires as the popup opens and closes; see [SelectProps.onOpenChange]. */
    var onOpenChange: ((open: Boolean) -> Unit)?
}

external val AutoComplete: ComponentType<AutoCompleteProps>

external interface DatePickerProps : PropsWithChildren {
    /**
     * The selected date, as a `Dayjs` (or null for empty) — antd's own date type, not a string. Without this
     * the picker is uncontrolled, and a value the form already holds never reaches the field.
     */
    var value: Dayjs?

    /** Whether to pick a time as well as a day; set for a `date-time` field so the time is not lost. */
    var showTime: Boolean?

    /** What the empty picker says, such as a range end's "from" (issue #1500). */
    var placeholder: String?

    /**
     * Whether the panel offers "Now". Off for a time entered in the client's zone (issue #1235): antd's now is the
     * browser's wall clock, which read in the client's zone is not now there.
     */
    var showNow: Boolean?

    /** antd calls this with (date, dateString): the Dayjs object and its formatted text. */
    var onChange: ((date: Dayjs?, dateString: String) -> Unit)?

    /** React style object; see [InputProps.style] for why a width belongs here and not in the stylesheet. */
    var style: dynamic
}

external val DatePicker: ComponentType<DatePickerProps>

/**
 * A floating card anchored to its child (issue #789): the forms list's Needs Review / Finished chip opens one on
 * click to show the workflows behind it. Controlled through [open] / [onOpenChange] so the content can be fetched
 * the first time it opens rather than for every row up front.
 */
external interface PopoverProps : PropsWithChildren {
    /** The card's heading -- a string or a React node. */
    var title: dynamic
    /** The card's body -- a React node. */
    var content: dynamic
    /** What opens it: `"click"` here, since a chip is a control, not a hover target. */
    var trigger: String?
    var open: Boolean?
    var onOpenChange: ((Boolean) -> Unit)?
    var placement: String?
}

external val Popover: ComponentType<PopoverProps>

/**
 * antd's confirm popover (issue #832): wraps a control, and asks before [onConfirm] runs -- an approval, which cannot
 * be taken back. [title] is the question, [okText]/[cancelText] its answers; [disabled] lets the wrapped control act
 * as though unwrapped (it never opens).
 *
 * Anchored to the wrapped control rather than centered (issue #1049): [placement] says which side and edge it opens
 * from ("bottomRight" opens below, its right edge on the control's), and antd flips it when that would leave the
 * visible area. [open] with [onOpenChange] makes it controlled -- a click outside or Cancel asks to close.
 * [okButtonProps] is antd's props object for the answer button (`danger`, `loading`).
 */
external interface PopconfirmProps : PropsWithChildren {
    var title: dynamic
    var description: dynamic
    var okText: String?
    var cancelText: String?
    var onConfirm: (() -> Unit)?
    var disabled: Boolean?
    var open: Boolean?
    var onOpenChange: ((Boolean) -> Unit)?
    var placement: String?
    var okButtonProps: dynamic
}

external val Popconfirm: ComponentType<PopconfirmProps>

/**
 * antd's `Tooltip`: a short note beside its one child, drawn in a layer of its own -- outside any scroll box, so a cell
 * near a table's edge does not clip it. [open] makes it controlled: shown while true, whatever the pointer does, as a
 * data grid uses it to say why an edit was refused (issue #1952). [placement] as for [Popconfirm].
 */
external interface TooltipProps : PropsWithChildren {
    var title: dynamic
    var open: Boolean?
    var placement: String?
}

external val Tooltip: ComponentType<TooltipProps>

/**
 * antd's dialog (issue #791): the forms list's workflow column explains an ineligible workflow in one. Controlled
 * by [open]; [onCancel] is the close (the corner X, Escape, a click outside); [footer] a node, or `null` for none.
 */
external interface ModalProps : PropsWithChildren {
    var open: Boolean?
    var title: dynamic
    var onCancel: (() -> Unit)?
    var footer: dynamic
}

external val Modal: ComponentType<ModalProps>

/** Layout helper that spaces its children; used to lay out the demo row. */
external interface SpaceProps : PropsWithChildren

external val Space: ComponentType<SpaceProps>

external interface TableProps : Props {
    /** Column configs, each an antd `{ title, dataIndex, key, width? }` object. */
    var columns: Array<dynamic>
    /** Row data, each a plain object keyed by the columns' dataIndex plus a `key`. */
    var dataSource: Array<dynamic>
    /** `false` to hide paging or a paging config object. */
    var pagination: dynamic
    /** Per-row props; antd calls it with (record, index) and uses the returned `{ onClick, style }`. */
    var onRow: ((record: dynamic, index: Int) -> dynamic)?
    /** Field on each row used as its React key. */
    var rowKey: String?
    /** "large" | "middle" | "small". */
    var size: String?
    /**
     * `"fixed"` makes the declared column widths **authoritative**; left unset, the browser's auto table
     * layout treats them as hints and hands width to whichever column has the longest unbreakable content.
     *
     * That difference is visible rather than theoretical: with auto layout one 41-character email address
     * took 298px of a 220px column while the three date columns -- whose content is a fixed 153px and cannot
     * be shortened -- were squeezed to 138 and wrapped onto a second line. The column that *could* have given
     * way took from the ones that could not.
     */
    var tableLayout: String?
    /**
     * antd's scroll config, e.g. `js("({ x: 1200 })")`: a number under `x` is the table's **minimum** width.
     * Under [tableLayout] `"fixed"` the one column declared without a width takes whatever the declared
     * widths leave -- which in a narrow card is nothing, and it is crushed to a sliver. A minimum keeps that
     * column a real column and lets the table scroll inside its wrapper instead, which is the failure mode a
     * person can work with.
     */
    var scroll: dynamic
    /**
     * Fires on a table change -- here, a column-header sort. antd calls it with (pagination, filters, sorter);
     * the sorter carries `{ field, order }`, `order` being "ascend" | "descend" | undefined (undefined when a
     * header is toggled back to unsorted). Used to drive a **server-side** re-fetch (issue #411).
     */
    var onChange: ((pagination: dynamic, filters: dynamic, sorter: dynamic) -> Unit)?
}

external val Table: ComponentType<TableProps>

external interface ProgressProps : Props {
    /** How far, from 0 to 100. */
    var percent: Int?
    /** "active" (animated, under way) | "exception" | "normal" | "success". */
    var status: String?
    /** "small" | "default". */
    var size: String?
}

/** antd's progress bar: an upload's (issue #1840). */
external val Progress: ComponentType<ProgressProps>
