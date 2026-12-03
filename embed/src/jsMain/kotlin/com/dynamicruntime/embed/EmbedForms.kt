package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.currentApprovals
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The visitor's own forms as a site's page reads them (issue #2007): the backend's rows reshaped into what a page draws,
 * so a site's code need not know how a form is stored. Pure, so it is tested under Node.
 *
 * A form is `{ id, client, createdAt, updatedAt, traits, columns }`: `traits` is each trait's id to its data, as
 * `createForm` takes them, and `columns` the client's forms-list columns for it, each a `label` and the `value` shown.
 * Asked for with its state, a form also has `approvals`: each approval task given in a workflow the form is in, as
 * `{ workflow, task, approvedAt }`, counting only those of the form's current time in the workflow, as the app does.
 */
object EmbedForms {
    /** One stored form, from the backend's row; with [states], the form's state entries, its approvals too. */
    fun formOf(row: Map<String, Any?>, states: List<Map<String, Any?>>? = row[GDF.states]?.toJsonListOfMaps()): Map<String, Any?> {
        val form = linkedMapOf(
            "id" to row[GDF.gedraId],
            "client" to row[GDF.client],
            "createdAt" to row[GDF.createdAt],
            "updatedAt" to row[GDF.updatedAt],
            "traits" to row[GDF.entries].toJsonListOfMaps().mapNotNull { entry ->
                entry[GE.traitId].toOptStr()?.let { it to entry[GE.data] }
            }.toMap(),
            "columns" to row[GDF.displayValues].toJsonListOfMaps().map { mapOf("label" to it[UF.label], "value" to it[UF.value]) },
        )
        if (states != null) form["approvals"] = approvalsOf(states)
        return form
    }

    /** The approvals that count among a form's [states], for each workflow that has any: see the class doc. */
    fun approvalsOf(states: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val workflows = states.filter { it[GE.traitId].toOptStr() == WFS.workflowApproval }
            .mapNotNull { it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() }.distinct()
        return workflows.flatMap { workflow ->
            currentApprovals(states, workflow).map { (task, data) ->
                mapOf("workflow" to workflow, "task" to task, "approvedAt" to data[WFS.approvedAt])
            }
        }
    }

    /**
     * A page of the visitor's forms, from the listing's envelope: `forms`, most recently written first; `total`, how many
     * there are; and `hasMore`, whether a later page has more.
     */
    fun pageOf(envelope: Map<String, Any?>): Map<String, Any?> {
        val forms = envelope[EP.items].toJsonListOfMaps().map { formOf(it) }
        return linkedMapOf(
            "forms" to forms,
            "total" to ((envelope[EP.numAvailable] as? Number)?.toInt() ?: forms.size),
            "hasMore" to (envelope[EP.hasMore] == true),
        )
    }

    /**
     * One form, from the fetch's envelope, which has it under `item`, as every endpoint answering one resource does; with
     * [states], the envelope of its state's fetch, its approvals too.
     */
    fun itemOf(envelope: Map<String, Any?>, states: Map<String, Any?>? = null): Map<String, Any?> =
        formOf(envelope[EP.item].toJsonMapOrEmpty(), states?.let { it[EP.results].toJsonMapOrEmpty()[GDF.states].toJsonListOfMaps() })
}
