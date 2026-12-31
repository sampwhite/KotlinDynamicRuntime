package com.dynamicruntime.common.schema


/**
 * A conditional-presence rule: JSON Schema's `if` / `then` / `else`, narrowed to the one shape the entity
 * model actually needs — *this property is required (or forbidden) depending on what that property holds*
 * (issue #253).
 *
 * The everyday case is the commonest shape a trait's data takes:
 *
 * ```json
 * { "hasValue": true, "value": "approve" }
 * ```
 *
 * with `value` permitted only when `hasValue` is true. A [SchVariants] discriminator cannot express it — that
 * selects between *named branches* on a *string* property — so this is a second mechanism rather than a
 * generalization of the first. The two share only their consequence for a form, which must redraw when the
 * watched field changes.
 *
 * **Only this shape is supported, and anything else is refused at parse time** rather than partly honored.
 * See [parseCondition] for what that costs and why it is still the right trade.
 *
 * **One condition per type.** JSON Schema allows a single `if`/`then`/`else` per schema object; expressing two
 * independent conditions needs `allOf`, which this layer does not read. A type wanting two conditional fields
 * is therefore not expressible yet — deliberately noted rather than worked around, since the workaround would
 * be a private construct nobody else understands.
 */
class SchCondition(
    /** The property whose value decides. */
    val property: String,
    /** The value [property] must hold for the `then` side to apply. */
    val value: Any?,
    /** Properties required when the condition holds. */
    val thenRequired: Set<String>,
    /** Properties forbidden when the condition holds. */
    val thenForbidden: Set<String>,
    /** Properties required when it does not. */
    val elseRequired: Set<String>,
    /** Properties forbidden when it does not. */
    val elseForbidden: Set<String>,
) {
    /**
     * Whether the condition holds for [data], an object of [type]: [property] has a value **and** it equals [value]. A
     * property left out that declares a `default` has that value (issue #2087), since it is what a form draws for it and
     * what a save stores.
     *
     * With no default, having a value is half the test, and the important half. JSON Schema's `if` evaluates a subschema,
     * and a bare `properties` check passes *vacuously* when the property is absent — so an omitted `hasValue` would
     * satisfy `{"hasValue": {"const": true}}` and demand the dependent field from a payload that said nothing.
     * The emitted `if` says so too, with its own `required`. A stock validator, which gives a `default` no meaning, reads
     * an omitted one as no match; it agrees on stored data, where a required property's default is filled in
     * ([withDefaults]).
     *
     * Equality is [constMatches], the same rule `const` uses: exact, else equal string form, so a value that
     * arrived as `"true"` from a query string is the same answer as `true` to the question being asked.
     *
     * Read from the payload as it arrived rather than as it coerced, so validating and coercing agree — the
     * coerced map does not exist in validate-only mode, and a rule that answered differently between the two
     * would be a rule nobody could reason about.
     */
    fun holds(type: SchType, data: Map<*, *>): Boolean {
        val watched = type.properties[property]?.valueType
        val default = watched?.default
        if (default != null && isLeftOut(watched, property, data)) return constMatches(value, default)
        return data.containsKey(property) && constMatches(value, data[property])
    }

    /**
     * Whether the condition is on a **computed** property of [type] (`g-derived`, issue #2111), whose value is not known until
     * the write works it out. Data not yet written answers nothing about it: the value is absent, or the one stored before,
     * or one the caller made up. The check on what will be stored has it, and settles what the condition asks for.
     */
    fun awaitsWrite(type: SchType): Boolean = type.properties[property]?.valueType?.derived == true

    /**
     * Whether the condition holds for [data], an object of [type], or null while the answer is not known ([awaitsWrite]). It
     * is known of data that is [written], with its computed values in it, and where the page has [workedOut] the answer
     * (issue #2126, [pageValues]).
     */
    fun verdict(type: SchType, data: Map<*, *>, written: Boolean = false, workedOut: Boolean? = null): Boolean? =
        if (!written && awaitsWrite(type)) workedOut else holds(type, data)

    /** The properties [data], an object of [type], must have by this condition: none while the answer is not known ([verdict]). */
    fun requiredOf(type: SchType, data: Map<*, *>, written: Boolean = false, workedOut: Boolean? = null): Set<String> =
        verdict(type, data, written, workedOut)?.let(::requiredWhen).orEmpty()

    /** The properties [data], an object of [type], may not have by this condition; see [requiredOf]. */
    fun forbiddenOf(type: SchType, data: Map<*, *>, written: Boolean = false, workedOut: Boolean? = null): Set<String> =
        verdict(type, data, written, workedOut)?.let(::forbiddenWhen).orEmpty()

    /**
     * The properties whose place in an object of [type] is settled only as it is written ([awaitsWrite]): none where the page
     * has [workedOut] the answer.
     */
    fun undecidedOf(type: SchType, workedOut: Boolean? = null): Set<String> =
        if (awaitsWrite(type) && workedOut == null) decided else emptySet()

    /** Every property this condition requires or forbids, whichever way it comes out. */
    @Suppress("CollectionConcatenationToBuildCollection")
    val decided: Set<String> get() = thenRequired + thenForbidden + elseRequired + elseForbidden

    /** The properties that must be present, given whether the condition [holds]. */
    fun requiredWhen(holds: Boolean): Set<String> = if (holds) thenRequired else elseRequired

    /** The properties that must be absent, given whether the condition [holds]. */
    fun forbiddenWhen(holds: Boolean): Set<String> = if (holds) thenForbidden else elseForbidden
}
