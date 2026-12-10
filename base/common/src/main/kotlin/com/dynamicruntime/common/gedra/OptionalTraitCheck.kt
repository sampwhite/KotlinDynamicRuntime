package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.formRequirementFailures
import com.dynamicruntime.common.schema.refName
import com.dynamicruntime.common.util.toOptStr

/**
 * What makes an **optional** trait required in practice (issue #1948): what an untouched entry of [trait] -- `{}` --
 * fails, as [store] has its type. Apart, the fields its data type requires on its own, and those a **form** requires
 * of it through [store]'s layouts, as a workflow's pages draw them ([formRequirementFailures], the rule the workflow's
 * save and its page run), each in the order the type declares them. Empty for a trait or type the store does not have,
 * which other checks report.
 *
 * Not asked of a trait a task or a form type shows only once it has a value (`WfTraitRef.onlyWithValue`, issue #2071): no
 * form sends an entry for it.
 *
 * The data allows an optional trait whose type requires a field: a form may hold no entry of the trait, and the field is
 * required only inside an entry that exists. A workflow's form does not. It sends an entry for every trait it draws,
 * `{}` when untouched, and checks it, so the required field makes the trait required there.
 *
 * Three kinds of required field are not this:
 * - **A field required only inside a conditional's `then`**, which is how a *gate* says "optional, but complete when
 *   given": a yes/no field, and the trait's other fields required only on yes. An untouched trait passes as `{}`. A
 *   layout's requirement of such a field asks nothing of `{}` either, since the schema withdraws the field while its
 *   gate is unanswered.
 * - **A key field** (`g-primaryKey`): an entry cannot exist without its key, so requiring it adds nothing.
 * - **A field nobody types in**: one a counter fills (`g-counter`) or one derived (`g-derived`). The form asks nothing
 *   of the person for it, so it makes nothing required of them.
 *
 * A gate's own yes/no field is not exempt. Required by the data type, it makes `{}` fail as any required field does,
 * and required by a form's layout, it makes the trait required on that form.
 *
 * Theme: #CFGFG.
 */
fun requiredOfEmptyEntry(trait: GedraTrait?, store: KdrSchemaStore): EmptyEntryRequirements {
    val typeName = trait?.dataSchema?.get(SCH.dRef).toOptStr()?.let { refName(it) } ?: return EmptyEntryRequirements.none
    val type = store.types[typeName] ?: return EmptyEntryRequirements.none
    val asked = type.properties.values
        .filter { it.name !in type.primaryKey && it.valueType.counter == null && !it.valueType.derived }
        .map { it.name }
    val byForm = formRequirementFailures(type, store.layouts, emptyMap<String, Any?>())
        .filter { it.code == SchFailCode.missingRequired }.map { it.path }.toSet()
    return EmptyEntryRequirements(asked.filter { it in type.required }, asked.filter { it in byForm })
}

/** What an untouched entry fails ([requiredOfEmptyEntry]): the fields its [data] requires, and those a [form] does. */
class EmptyEntryRequirements(val data: List<String>, val form: List<String>) {
    fun isEmpty(): Boolean = data.isEmpty() && form.isEmpty()

    companion object {
        val none = EmptyEntryRequirements(emptyList(), emptyList())
    }
}

/**
 * The warning that [subject] -- "Workflow 'acme.createForm'", say -- lists [traitId] as optional, [where] it does (" in
 * task 'identify'", or empty), though [required] makes the trait required there in practice ([requiredOfEmptyEntry]).
 * [mayOnlyShow] is whether it could show the trait only once it has a value instead (issue #2071), as creation can't.
 */
fun optionalTraitWarning(
    subject: String,
    traitId: String,
    where: String,
    required: EmptyEntryRequirements,
    mayOnlyShow: Boolean,
): String {
    val clauses = buildList {
        if (required.data.isNotEmpty()) add("its data requires ${fieldsNamed(required.data)} outside a gate")
        if (required.form.isNotEmpty()) add("the workflow's form requires ${fieldsNamed(required.form)}")
    }
    fun them(fields: List<String>) = if (fields.size == 1) "it" else "them"
    val fix = buildList {
        add("make the trait required$where")
        val gated = them(required.data)
        if (required.data.isNotEmpty()) add("gate $gated: a yes/no field, with $gated required only on yes")
        if (required.form.isNotEmpty()) add("drop the form's requirement of ${them(required.form)}")
        if (mayOnlyShow) {
            add("show the trait only once it has a value ('${WFD.onlyWithValue}': true), when another workflow collects it")
        }
    }
    return "$subject lists the trait '$traitId' as optional$where, but ${clauses.joinToString(", and ")}. A form that " +
        "draws the trait sends an entry for it and checks it, so the trait is required there in practice. " +
        "${fix.joinToString(", or ").replaceFirstChar { it.uppercase() }}."
}

/** [fields] as a sentence names them: "the field 'a'", or "the fields 'a' and 'b'". */
private fun fieldsNamed(fields: List<String>): String {
    val quoted = fields.map { "'$it'" }
    return if (quoted.size == 1) "the field ${quoted.single()}" else "the fields ${inWords(quoted)}"
}

/** What a configuration with an optional trait warned about ([optionalTraitWarning]) keeps. */
const val optionalTraitKept = "Kept as written; this is a warning."

/** [quoted] as a sentence lists them: `'a' and 'b'`, or `'a', 'b', and 'c'`. */
private fun inWords(quoted: List<String>): String = when (quoted.size) {
    1 -> quoted.single()
    2 -> "${quoted[0]} and ${quoted[1]}"
    else -> "${quoted.dropLast(1).joinToString(", ")}, and ${quoted.last()}"
}
