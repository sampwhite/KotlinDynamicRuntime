package com.dynamicruntime.webapp

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * The workflow endpoints the create and core details edit pages use (issue #536, #659). All are gedra-section endpoints
 * whose handlers read `cxt.client`, so the **shared** path answers for the caller's own client -- which is what a
 * creation workflow always is. A core details workflow is resolved against a stored form, and that form may be another
 * client's (an `allClients` admin, issue #714): then the view and its save take that client's copy of the path,
 * `clientPath`, so the core details workflow is that client's and the save is checked under its rules. The page passes
 * the client only when the copy exists (see `clientOfResolvedPath`); null keeps the shared path.
 */
object WorkflowApi {
    /**
     * The client's creation workflow, resolved and self-contained ([WorkflowView]), or **null** when the client
     * has none (`found=false`) — the page's signal to fall back to the trait picker. [drawnFtype] is the ftype
     * Design View asks for it to be drawn for (issue #1903).
     */
    suspend fun fetchCreationView(drawnFtype: String? = null): WorkflowView? =
        viewOf(Http.getApi(GEP.workflowView + queryString(drawnFor(drawnFtype)))[EP.results].toJsonMapOrEmpty())

    /** The ftype Design View asks a page to be drawn for (issue #1903), as the query; nothing while it is off. */
    private fun drawnFor(drawnFtype: String?): Map<String, Any?> =
        if (drawnFtype.isNullOrEmpty() || !designViewRequested()) emptyMap() else mapOf(DSV.drawnFtype to drawnFtype)

    /**
     * The **core details workflow** resolved against the form [gedraId] (issue #659), each task seeded from the form's
     * current entries; **null** when the client has no core details workflow (`found=false`). The `gedraId` query arg
     * is what makes the endpoint resolve the core details workflow rather than the creation workflow. [client] is the
     * form's client when its copy of the path exists (issue #714), else null for the caller's own.
     */
    suspend fun fetchCoreDetailsView(gedraId: String, client: String? = null, drawnFtype: String? = null): WorkflowView? =
        viewOf(
            Http.getApi(
                pathFor(GEP.workflowView, client) + queryString(mapOf<String, Any?>(GDF.gedraId to gedraId) + drawnFor(drawnFtype)),
            )[EP.results].toJsonMapOrEmpty(),
        )

    /**
     * A **normal workflow** [workflowId] resolved against the form [gedraId] (issue #791) -- what the forms list's
     * workflow column opens. Null when the backend has no such workflow for this caller (`found=false`); a workflow
     * the caller may not see is refused with a 404, which the page shows as its load error. [client] as for
     * [fetchCoreDetailsView].
     */
    suspend fun fetchWorkflowView(workflowId: String, gedraId: String, client: String? = null): WorkflowView? =
        viewOf(
            Http.getApi(pathFor(GEP.workflowView, client) + queryString(mapOf(WFD.workflowId to workflowId, GDF.gedraId to gedraId)))[EP.results]
                .toJsonMapOrEmpty(),
        )

    /**
     * The workflow [workflowId] as the caller's client defines it (issue #2149), with no form: what kind it is, what it is
     * called, and its phase. Refused with a 404 when the caller's client runs no such workflow, or shows them none.
     */
    suspend fun fetchDefinedView(workflowId: String): WorkflowView? =
        viewOf(Http.getApi(GEP.workflowView + queryString(mapOf(WFD.workflowId to workflowId)))[EP.results].toJsonMapOrEmpty())

    /** Puts form [gedraId] into normal workflow [workflowId] (issue #791); refused with the reasons when it is not eligible. */
    suspend fun engage(gedraId: String, workflowId: String, client: String? = null) {
        Http.sendApi("POST", pathFor(GEP.workflowEngage, client), mapOf(GDF.gedraId to gedraId, WFD.workflowId to workflowId))
    }

    /**
     * Approves approval task [taskId] of normal workflow [workflowId] for form [gedraId] (issue #787). The endpoint
     * decides who may and when -- by the approval's rule, by default a reviewer who does not own the form (issue #1595),
     * on the current task, once -- and a refusal comes back as the error it raised. [client] as for
     * [fetchCoreDetailsView]. [stepId] is the step the page showed (issue #1702), which the endpoint refuses once it is
     * no longer the one the form waits on; left out, the task's one step.
     */
    suspend fun approve(gedraId: String, workflowId: String, taskId: String, client: String? = null, stepId: String? = null) {
        Http.sendApi(
            "POST", pathFor(GEP.workflowApprove, client),
            buildMap {
                put(GDF.gedraId, gedraId)
                put(WFD.workflowId, workflowId)
                put(GDF.taskId, taskId)
                stepId?.let { put(GDF.stepId, it) }
            },
        )
    }

    /**
     * Takes task [taskId] from its pool, as a person in it -- or, with [release], gives it back as the person it is
     * assigned to (issue #1937) -- naming the caller in the field that assigns it, or clearing it. A refusal (someone
     * took it first) comes back as the error it raised. [client] as for [fetchCoreDetailsView].
     */
    suspend fun takeStep(gedraId: String, workflowId: String, taskId: String, client: String? = null, release: Boolean = false) {
        Http.sendApi(
            "POST", pathFor(if (release) GEP.workflowRelease else GEP.workflowTake, client),
            mapOf(GDF.gedraId to gedraId, WFD.workflowId to workflowId, GDF.taskId to taskId),
        )
    }

    /**
     * Reverses step [stepId] of approval task [taskId] (issue #1787), and every later step and approval of the workflow
     * with it, as an administrator of the form's client, for [reason]. [stepId] is null for an approval given at once.
     */
    suspend fun reverseApproval(
        gedraId: String, workflowId: String, taskId: String, reason: String, client: String? = null, stepId: String? = null,
    ) {
        Http.sendApi(
            "POST", pathFor(GEP.workflowReverseApproval, client),
            buildMap {
                put(GDF.gedraId, gedraId)
                put(WFD.workflowId, workflowId)
                put(GDF.taskId, taskId)
                stepId?.let { put(GDF.stepId, it) }
                put(GDF.reason, reason)
            },
        )
    }

    /**
     * Posts a task's collected entries; the outcome is either a refusal naming what is missing, or the form.
     * [client] as for [fetchCoreDetailsView]: the form's client's copy of the save, so it runs under that client's rules.
     */
    suspend fun save(body: Map<String, Any?>, client: String? = null): WorkflowSaveOutcome =
        parseSaveOutcome(Http.sendApi("POST", pathFor(GEP.workflowSave, client), body)[EP.results].toJsonMapOrEmpty())

    /**
     * The workflows behind form [gedraId]'s Needs Review or Finished chip (issue #789) -- [cfact] names which.
     * Asked of the form's own client's surface, resolved by the backend (a client that varies nothing has only
     * the shared endpoint, bound to the caller's own client), for the reason the core details page resolves its path:
     * an `allClients` admin may be looking at another client's form.
     */
    suspend fun fetchSingletonWorkflows(gedraId: String, cfact: String): List<SingletonWorkflow> {
        val path = fetchFormEndpoint(HttpMethod.GET.name, GEP.formDocSingletonWorkflows, formClientOf(gedraId))
            .endpoints.firstOrNull()?.path ?: GEP.formDocSingletonWorkflows
        val results = Http.getApi(path + queryString(mapOf(GDF.gedraId to gedraId, WFD.cfact to cfact)))[EP.results]
        return parseSingletonWorkflows(results.toJsonMapOrEmpty())
    }

    /**
     * The traits of form [gedraId] locked for the caller (issue #857), from its own client's surface, resolved by the
     * backend as the chip's lookup is -- what the raw editor draws read-only and may offer to override -- and whether
     * the whole form is kept to its owner from the caller (issue #1433).
     */
    suspend fun fetchLocks(gedraId: String): FormLocks {
        val path = fetchFormEndpoint(HttpMethod.GET.name, GEP.formDocLocks, formClientOf(gedraId))
            .endpoints.firstOrNull()?.path ?: GEP.formDocLocks
        return parseFormLocks(Http.getApi(path + queryString(mapOf(GDF.gedraId to gedraId)))[EP.results].toJsonMapOrEmpty())
    }

    /** The client's copy of a bare workflow path when a [client] is given, else the shared path. */
    private fun pathFor(barePath: String, client: String?): String =
        if (client == null) barePath else clientPath(barePath, client)
}

/**
 * A fetched view, parsed, with the names of the users its form names remembered first (issue #1937) for the user fields
 * it draws.
 */
private fun viewOf(results: Map<String, Any?>): WorkflowView? {
    UserNameCache.rememberAll(results[GDF.users])
    return parseWorkflowView(results)
}
