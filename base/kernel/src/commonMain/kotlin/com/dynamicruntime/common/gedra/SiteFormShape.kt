package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.currentApprovals
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * The keys of a form as a site's page reads it (issues #2007, #2034): `{ id, client, createdAt, updatedAt, traits,
 * columns, approvals }`, where `traits` is each trait's id to its data and `approvals` is what [formApprovals] gives. In
 * the kernel so the two that shape one give the same shape: the embed script, reshaping the forms listing's rows for a
 * visitor's own forms, and a backend endpoint answering a site's anonymous visitors (`SiteForms`).
 */
@Suppress("ConstPropertyName")
object SFORM {
    /** The form's id. */
    const val id = "id"

    /** The form's client. */
    const val client = "client"

    /** When the form was created. */
    const val createdAt = "createdAt"

    /** When the form was last written. */
    const val updatedAt = "updatedAt"

    /** Each trait's id to its data, as `createForm` takes them. */
    const val traits = "traits"

    /** The client's forms-list columns for the form, each a [label] and the [value] shown. */
    const val columns = "columns"

    /** A column's label. */
    const val label = "label"

    /** A column's value, as shown. */
    const val value = "value"

    /** The approvals that count, each a [workflow], [task], and [approvedAt]. */
    const val approvals = "approvals"

    /** The workflow an approval was given in. */
    const val workflow = "workflow"

    /** The approval task, or `<task>.<step>` for a step of an ordered one. */
    const val task = "task"

    /** When the approval was given. */
    const val approvedAt = "approvedAt"
}

/**
 * The approvals that count among a form's [states] (issues #2007, #2034), for each workflow that has any: each approval
 * task given in a workflow the form is in, as `{ workflow, task, approvedAt }`, counting only those of the form's
 * current time in the workflow ([currentApprovals]), as the app does.
 */
fun formApprovals(states: List<Map<String, Any?>>): List<Map<String, Any?>> {
    val workflows = states.filter { it[GE.traitId].toOptStr() == WFS.workflowApproval }
        .mapNotNull { it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() }.distinct()
    return workflows.flatMap { workflow ->
        currentApprovals(states, workflow).map { (task, data) ->
            mapOf(SFORM.workflow to workflow, SFORM.task to task, SFORM.approvedAt to data[WFS.approvedAt])
        }
    }
}
