package com.dynamicruntime.webapp

import com.dynamicruntime.common.schema.SchFailure
import com.dynamicruntime.common.schema.causedBy
import com.dynamicruntime.common.schema.childKeyOf
import com.dynamicruntime.common.schema.offeredChoices
import com.dynamicruntime.common.schema.formRequirementFailures
import com.dynamicruntime.common.schema.SchOption
import com.dynamicruntime.common.schema.SchLayoutField
import com.dynamicruntime.common.schema.SchLabelSource
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The outcome of checking a set of form values against an endpoint's **input** type: the [failures] to show,
 * and the [coerced] payload the coercion produced.
 *
 * The coerced value is kept whether or not it validated, because the two callers want it in both states: a
 * clean check hands [payload] to the wire, while a failing one still renders the coerced text in a panel so the
 * complaint sits on the payload as it would actually be sent. [payload] is that same coerced value as a map,
 * but only when nothing failed -- a caller reads it and knows the read is safe to send.
 */
class InputCheck(val failures: List<SchFailure>, val coerced: Any?) {
    /** No failures: the form is valid against the endpoint's input schema. */
    val isValid: Boolean get() = failures.isEmpty()

    /** The coerced payload to send, or null when something failed (so it is never sent). */
    val payload: Map<String, Any?>? get() = if (isValid) coerced.toJsonMapOrEmpty() else null
}

/**
 * Coerces and validates [values] against [type] as a **request** (issue #254): a `g-derived` field is neither
 * demanded of the person filling the form in nor taken from them, which is what `forInput` selects -- the same
 * kernel validates responses elsewhere, where those fields are ordinary values, so the direction is passed
 * rather than inferred.
 *
 * `keepAdditionalProperties` keeps an undeclared key rather than dropping it: it is a failure either way, but a
 * form has to keep showing the key its error names, or the complaint points at something no longer on screen.
 * It never reaches the wire, because a failure stops the send.
 *
 * Pure -- the shared kernel does the work -- so both the endpoint catalog and the new-form page check input
 * identically, and the rule is covered by `jsNodeTest` rather than only by driving a browser.
 */
fun checkInput(type: SchType, values: Map<String, Any?>, labelOf: SchLabelSource? = null): InputCheck {
    val result = coerceAndValidate(type, values, SchOpts(keepAdditionalProperties = true, forInput = true, labelOf = labelOf))
    return InputCheck(result.failures, result.value)
}

/**
 * [checkInput], then the **form requirements** of a workflow's form (issue #1022) under its field [layouts]: a field
 * its layout requires, a choice it does not offer. Judged over the coerced values, as the backend judges what it
 * receives, by the same kernel rule ([formRequirementFailures]) the workflow's save and task status run -- so a page
 * never sends what its form would refuse, nor refuses what the backend would accept. [given] are the fields a counter
 * gives an id when the form is saved (issue #1852), which the form asks nothing for.
 */
fun checkFormInput(
    type: SchType,
    values: Map<String, Any?>,
    layouts: Map<String, SchLayout>,
    given: Set<String> = emptySet(),
): InputCheck {
    // What the form calls a field (issue #1918), for a message that gives its label.
    val opts = FormOpts(friendly = true, fieldLayouts = layouts)
    val labelOf: SchLabelSource = { owner, field, data -> layoutCopy(owner, field, data.toJsonMapOrEmpty(), opts)?.label }
    val check = checkInput(type, values, labelOf)
    val form = formRequirementFailures(type, layouts, check.coerced as? Map<*, *> ?: values, excused = given, labelOf = labelOf)
    return if (form.isEmpty()) check else InputCheck(check.failures + form, check.coerced)
}

/**
 * The [check] of an edit's values without the failures the person at the form can neither see nor have caused (issue
 * #2139): in a field the form does not draw ([draws], by name), and in the [stored] data already, the same way. The save
 * takes those as they are. A problem at a field the form draws stays, since there it can be put right. Pure.
 */
fun withoutUnseen(check: InputCheck, type: SchType, stored: Map<String, Any?>, draws: (String) -> Boolean): InputCheck {
    val (unseen, seen) = check.failures.partition { f -> !f.formRequirement && childKeyOf(f.path, "")?.let { !draws(it) } == true }
    if (unseen.isEmpty()) return check
    val caused = unseen.causedBy(stored, check.coerced) { checkInput(type, stored).failures }.toSet()
    return InputCheck(check.failures.filter { it in seen || it in caused }, check.coerced)
}

/**
 * The choices a form's choice control lists for a field of type [vt] under its layout entry [entry] (issue #1022):
 * the choices the form offers ([offeredChoices]), and -- when the field already holds a [value] the schema allows but
 * the form does not offer, saved elsewhere -- that value too, labeled from the schema and marked, so it reads as what
 * it is rather than as a bare value. Null when the field has no closed list. Pure.
 */
fun formChoiceList(vt: SchType, entry: SchLayoutField?, value: Any?): List<SchOption>? {
    val offered = offeredChoices(vt, entry) ?: return null
    val held = value.toOptStr()?.takeIf { it.isNotBlank() } ?: return offered
    if (offered.any { it.value == held }) return offered
    val fromSchema = vt.options?.firstOrNull { it.value == held } ?: return offered
    return offered + SchOption(held, "${fromSchema.label} (not offered on this form)")
}
