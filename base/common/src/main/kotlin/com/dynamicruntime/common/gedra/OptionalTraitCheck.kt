package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.util.toOptStr

/**
 * The fields that make an **optional** trait required in practice (issue #1948): those [trait]'s data type requires on
 * its own, as [store] has the type, in the order the type declares them. Empty for a trait or type the store does not
 * have, which other checks report.
 *
 * The data allows an optional trait whose type requires a field: a form may hold no entry of the trait, and the field is
 * required only inside an entry that exists. A workflow's form does not. It sends an entry for every trait it draws,
 * `{}` when untouched, and checks it, so the required field makes the trait required there.
 *
 * Three kinds of required field are not this:
 * - **A field required only inside a conditional's `then`**, which is how a *gate* says "optional, but complete when
 *   given": a yes/no field, and the trait's other fields required only on yes. An untouched trait passes as `{}`.
 * - **A key field** (`g-primaryKey`): an entry cannot exist without its key, so requiring it adds nothing.
 * - **A field nobody types in**: one a counter fills (`g-counter`) or one derived (`g-derived`). The form asks nothing
 *   of the person for it, so it makes nothing required of them.
 *
 * A gate's own yes/no field is not exempt. Required by the data type, it makes `{}` fail as any required field does;
 * whether a form must answer it is the form's to say, as a requirement of its layout.
 */
fun requiredOutsideGate(trait: GedraTrait?, store: KdrSchemaStore): List<String> {
    val typeName = trait?.dataSchema?.get(SCH.dRef).toOptStr()?.let { refName(it) } ?: return emptyList()
    val type = store.types[typeName] ?: return emptyList()
    return type.properties.values
        .filter { it.name in type.required && it.name !in type.primaryKey }
        .filter { it.valueType.counter == null && !it.valueType.derived }
        .map { it.name }
}

/**
 * The warning that [subject] -- "Workflow 'acme.createForm'", say -- lists [traitId] as optional, [where] it does (" in
 * task 'identify'", or empty), though [fields] make the trait required there in practice ([requiredOutsideGate]).
 */
fun optionalTraitWarning(subject: String, traitId: String, where: String, fields: List<String>): String {
    val quoted = fields.map { "'$it'" }
    val named = if (quoted.size == 1) "the field ${quoted.single()}" else "the fields ${inWords(quoted)}"
    val them = if (quoted.size == 1) "it" else "them"
    return "$subject lists the trait '$traitId' as optional$where, but its data requires $named outside a gate. A form " +
        "that draws the trait sends an entry for it and checks it, so the trait is required there in practice. Make the " +
        "trait required$where, or gate $them: a yes/no field, with $them required only on yes."
}

/** What a configuration with an optional trait warned about ([optionalTraitWarning]) keeps. */
const val optionalTraitKept = "Kept as written; this is a warning."

/** [quoted] as a sentence lists them: `'a' and 'b'`, or `'a', 'b', and 'c'`. */
private fun inWords(quoted: List<String>): String = when (quoted.size) {
    1 -> quoted.single()
    2 -> "${quoted[0]} and ${quoted[1]}"
    else -> "${quoted.dropLast(1).joinToString(", ")}, and ${quoted.last()}"
}
