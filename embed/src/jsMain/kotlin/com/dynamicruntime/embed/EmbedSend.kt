package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.webapp.ApiError

/** The calls sending a form makes (issue #2029): `EmbedApi`'s on a page, and answers of their own in the tests. */
interface FormCalls {
    /** Engages the form [gedraId] in [client] with its `normal` workflow [workflowId]. */
    suspend fun engage(client: String, workflowId: String, gedraId: String)

    /**
     * Runs [plan]'s save in [client] with what [check] found the page holds, each trait's id to its data and, for an edit, the
     * fields of it the page speaks for, and returns the save's answer.
     */
    suspend fun save(client: String, plan: EmbedPlan, check: FormCheck): Map<String, Any?>
}

/** What came of sending a form. */
sealed class FormSent {
    /** Saved: [item] is the form created, or for an edit, `{ gedraId }` naming the form saved. */
    class Saved(val item: Map<String, Any?>) : FormSent()

    /** Not saved, since the workflow still needs the traits [unmetTraits], which the page sent nothing for. */
    class Unsaved(val unmetTraits: List<String>) : FormSent()

    /** Not sent, or refused, over what the visitor entered: [problems], each at its control as the page names it. */
    class Invalid(val problems: List<FormProblem>) : FormSent()

    /** Not sent: the page edits a form whose answers it was never filled with, so a blank control says nothing about them. */
    object Unfilled : FormSent()
}

/**
 * Sends the page's [values] (its controls' values, by name, all of them in [names]) through [plan]'s save in [client]
 * (issues #1977, #2029): checks them, with the page's lists closed up ([RowIndexes]); for a form that edits one, which
 * changes only the fields the page has controls for ([fieldsOf], issue #2140), in a `normal` workflow it is
 * not in yet ([EmbedPlan.engage]), engages it, once; then saves. A save the server refuses over particular fields is
 * [FormSent.Invalid], at those fields; any other failure, such as an engage the workflow's eligibility tests refuse, is
 * thrown.
 *
 * A form that edits one is sent only once its controls were [filled] from it. Until then they are blank because it is not
 * loaded, and sending them would clear what the visitor never saw.
 */
suspend fun sendForm(
    calls: FormCalls,
    client: String,
    plan: EmbedPlan,
    values: Map<String, Any?>,
    names: PageNames,
    filled: Boolean = true,
): FormSent {
    if (plan.gedraId != null && !filled) return FormSent.Unfilled
    val rows = RowIndexes.of(values)
    val check = checkForm(plan, rows.dataOf(values), fieldsOf(plan, names))
    if (check.problems.isNotEmpty()) return FormSent.Invalid(rows.onPage(check.problems))
    val answer = try {
        val id = plan.gedraId
        if (id != null && plan.engage) {
            calls.engage(client, plan.workflowId, id)
            plan.engage = false
        }
        calls.save(client, plan, check)
    } catch (e: ApiError) {
        val refused = refusedProblems(e.extraData[EP.failures].toJsonListOfMaps())
        if (refused.isEmpty()) throw e
        return FormSent.Invalid(rows.onPage(refused))
    }
    if (answer[WSF.saved] != true) return FormSent.Unsaved(answer[WSF.unmetTraits].toJsonListOfStrings())
    // A create answers with the form; an edit with its id alone.
    val item = plan.gedraId?.let { mapOf(GDF.gedraId to (answer[GDF.gedraId].toOptStr() ?: it)) } ?: answer[WSF.item].toJsonMapOrEmpty()
    return FormSent.Saved(item)
}
