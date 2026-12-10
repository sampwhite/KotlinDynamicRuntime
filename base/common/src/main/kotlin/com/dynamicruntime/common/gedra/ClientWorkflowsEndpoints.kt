package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModuleBuilder
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFP
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfParamsFrom
import com.dynamicruntime.common.gedra.workflow.WfVisibility
import com.dynamicruntime.common.gedra.workflow.WfVisibilityMode
import com.dynamicruntime.common.gedra.workflow.templateSlotsFromInfo
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/** The client page's workflows made from templates (issue #1120): the catalog, and the save. See [ClientWorkflowEdit]. */
internal fun SchModuleBuilder.clientWorkflowsEndpoints() {
    type(CWF.templateTypeName) {
        type = SCT.kObject
        description = "A workflow template (issue #1120): a global workflow a client's workflow can be made from."
        property(CWF.definition, "The template's definition: its id, kind, label, tasks, and rules.", required = true) {
            type = SCT.kObject
        }
        property(CWF.refusal, "Why a workflow cannot be made from it for this client now; absent when it can.")
    }

    type(CWF.workflowTypeName) {
        type = SCT.kObject
        description = "One of a client's workflows (issue #1120), as it runs."
        property(CWF.definition, "Its definition as it runs; one made from a template names it in `fromTemplate`.", required = true) {
            type = SCT.kObject
        }
        property(CWF.configName, "The stored configuration holding it; absent for one declared in code.")
        property(CWF.notEditable, "Why its slots cannot be changed here; absent when they can.")
        property(
            CWF.labels,
            "When its labels pull copy from a fragment file: each as the page's client sees it, the workflow's under " +
                "`${WFD.label}` and each task's under `${WFD.tasks}` by task id. Absent when none pulls any.",
        ) { type = SCT.kObject }
        property(
            CWF.params,
            "Its parameters as the page's client or sandbox runs them (issues #1356, #1384, #1635): who sees it, and for a " +
                "normal workflow its time windows and whether it is turned on, set here whoever declared the workflow.",
        ) { ref(CWF.paramsTypeName) }
    }

    // --- a workflow's parameters (issue #1356) ---
    type(CWF.settingTypeName) {
        type = SCT.kObject
        description = "One setting of a workflow's parameters: the values, when they were set, and by whom."
        property(
            WFP.params,
            "The values the scope set itself: `${WFP.windows}`, a normal workflow's time windows, each a half-open " +
                "`{start, end}` of moments, either bound optional; `${WFP.visibility}`, who sees the workflow, " +
                "`{${WFP.mode}, ${WFP.labels}}`; and `${WFP.enabled}`, whether a normal workflow is turned on, true or " +
                "false. A parameter absent here was not set by this setting.",
            required = true,
        ) { type = SCT.kObject }
        property(WFP.setAt, "When they were set; absent for values nobody has set.") { dateTime() }
        property(WFP.setBy, "The user who set them, by id.") { type = SCT.integer }
        property(WFP.setByName, "The user who set them, by name.")
    }
    type(CWF.paramsTypeName) {
        type = SCT.kObject
        description = "A workflow's parameters in a client or sandbox (issues #1356, #1386), with their earlier settings."
        property(
            WFP.inForce,
            "The parameters in force, each the scope's own, else -- on a sandbox -- its client's, else the default the " +
                "client's code declares. A parameter set nowhere is absent: no limits, seen by everybody, and turned on.",
            required = true,
        ) { type = SCT.kObject }
        property(
            WFP.from,
            "Where each parameter in force that is not the scope's own comes from, by key: " +
                "${WfParamsFrom.entries.joinToString(" or ") { "`${it.name}`" }}. Absent when every one is its own.",
        ) { type = SCT.kObject }
        property(WFP.current, "The scope's own setting; absent while it has set nothing.") { ref(CWF.settingTypeName) }
        property(WFP.history, "The scope's earlier settings, newest first, at most ${WFP.historyKept}.", required = true) {
            type = SCT.array
            items { ref(CWF.settingTypeName) }
        }
        property(WFP.parent, "On a sandbox: its client's own setting, which it follows for any parameter it does not set; absent while the client has none.") {
            ref(CWF.settingTypeName)
        }
        property(WFP.source, "The defaults the client's code declares, which it follows for any parameter nobody set; absent when there are none.") {
            type = SCT.kObject
        }
    }

    type(CWF.traitTypeName) {
        type = SCT.kObject
        description = "A trait a client's workflow may collect (issue #1120)."
        property(CCT.traitId, "The trait's id.", required = true)
        property(CWF.name, "The trait's name, as a form names it: its layout heading, else its title, else its id.", required = true)
        property(CWF.description, "What the trait is for.")
    }

    type(CWF.ftypeTypeName) {
        type = SCT.kObject
        description = "A client's form type (issue #1903), as a workflow's task that collects its form's type's traits meets it."
        property(FTYPE.ftypeId, "The type's id.", required = true)
        property(FTYPE.label, "What the type is called.", required = true)
        property(
            FTYPE.traits,
            "The traits a form of the type collects, each its `${WFD.traitId}`, whether it is `${WFD.required}`, and " +
                "`${WFD.onlyWithValue}` when it is shown only once the form has a value for it.",
            required = true,
        ) {
            type = SCT.array
            items { type = SCT.kObject }
        }
        property(
            CWF.workflows,
            "The client's normal workflows a form of the type has (issue #1905), by id: those bound to it, and those bound to " +
                "no type, which every form has.",
            required = true,
        ) {
            type = SCT.array
            items { type = SCT.string }
        }
    }

    type(CWF.catalogTypeName) {
        type = SCT.kObject
        description = "A client's workflows and the templates a workflow can be made from (issue #1120)."
        property(CLD.client, "The client.", required = true)
        property(CWF.templates, "The deployment's workflow templates.", required = true) {
            type = SCT.array
            items { ref(CWF.templateTypeName) }
        }
        property(CWF.workflows, "The client's workflows, in the order they are declared.", required = true) {
            type = SCT.array
            items { ref(CWF.workflowTypeName) }
        }
        property(CWF.traits, "The traits the client's workflows may collect.", required = true) {
            type = SCT.array
            items { ref(CWF.traitTypeName) }
        }
        property(CWF.ftypes, "The client's form types (issue #1903), whose traits a task may collect; absent when it has none.") {
            type = SCT.array
            items { ref(CWF.ftypeTypeName) }
        }
        property(CWF.timeZone, "The client's time zone, which a workflow's time windows are entered and shown in.")
        property(CWF.userLabels, "The user labels the client suggests, which a workflow's visibility may name.") {
            type = SCT.array
            items { type = SCT.string }
        }
    }

    itemEndpoint(
        UADEP.clientWorkflows,
        "A client's workflows (issue #1120): the templates a workflow can be made from -- each with why it cannot be " +
            "now, when it cannot -- the client's own, each with its template or why its slots cannot be changed here, " +
            "and the traits its workflows may collect. The caller's own client, or one an administrator who sees every " +
            "client names.",
        HttpMethod.GET,
        outputRef = CWF.catalogTypeName,
        inputFields = { overseenClientField(CLD.client, "The client whose workflows to list; the caller's own when absent.") },
        needsClientConfig = true,
    ) { c, request ->
        ClientWorkflowEdit.catalog(c, overseenClient(c, request[CLD.client].toOptStr()))
    }

    type(CWF.saveResultTypeName) {
        type = SCT.kObject
        description = "What saving a workflow made from a template did (issue #1120)."
        property(CLD.client, "The client.", required = true)
        property(CWF.configName, "The stored configuration the workflow is in.", required = true)
        property(CWF.slots, "The workflow's slots now, its id given.", required = true) { type = SCT.kObject }
        saveOutcomeFields()
        draftImpactField()
    }

    generalEndpoint(
        UADEP.clientWorkflowSave,
        "Makes a workflow from a template for a client, or changes the slots of one made so (issue #1120): its name, " +
            "and per data-entry task its label and the traits it collects. Stored as the workflow's overlay of the " +
            "template, in a configuration of its own for a new workflow, or where the workflow is. Then as every " +
            "editor's save: published and reloaded, or a draft for a client with a Shadow Sandbox, whose impact on the " +
            "live client's stored forms is reported for information. A live change leaving stored forms affected is " +
            "refused with the impact report unless the impact is acknowledged. A new workflow is seen only by whom " +
            "`${CWF.visibility}` names, administrators only by default, from before it exists; made as a draft, that " +
            "is the sandbox's, and the client's own is administrators only (issue #1384).",
        HttpMethod.POST,
        outputRef = CWF.saveResultTypeName,
        needsClientConfig = true,
        inputFields = {
            overseenClientField(CLD.client)
            field(
                CWF.slots,
                "The workflow's slots: `${WFD.workflowId}` (absent for a new workflow), `${WFD.fromTemplate}` (for a new " +
                    "workflow; a change takes its workflow's own, and refuses another), `${WFD.label}`, and `${WFD.tasks}`, " +
                    "each with its `${WFD.id}`, `${WFD.label}` and `${WFD.traits}` (a `${WFD.traitId}`, and `${WFD.required}` " +
                    "or `${WFD.onlyWithValue}`), and `${WFD.ftypeTraits}`, whether it also " +
                    "collects its form's type's traits (absent, as it is now); and for a normal workflow `${WFD.ftypes}`, the " +
                    "form types it is for, empty for every form (absent, as it is now).",
                required = true,
            ) { type = SCT.kObject }
            field(
                CWF.visibility,
                "For a new workflow: who sees it, `{${WFP.mode}, ${WFP.labels}}` -- `${WFP.mode}` " +
                    "${WfVisibilityMode.entries.joinToString(" or ") { "`${it.name}`" }}, and the user labels whose " +
                    "holders see a restricted one besides administrators. Absent, administrators only.",
            ) { type = SCT.kObject }
            field(
                IMP.acknowledgeImpact,
                "Save although forms the client stores would be affected; without it, such a save is refused with the " +
                    "impact report.",
            ) { type = SCT.boolean }
            expectedModeField()
            dryRunField()
        },
    ) { c, request ->
        val client = overseenClient(c, request[CLD.client].toOptStr())
        val gate = if (request[IMP.acknowledgeImpact] == true) ImpactGate.acknowledged else ImpactGate.refuse
        val visibility = request[CWF.visibility]?.let { raw ->
            try {
                WfVisibility.fromInfo(raw)
            } catch (e: KdrException) {
                throw KdrException.mkInput("The visibility does not read: ${e.message}")
            }
        }
        val slots = templateSlotsFromInfo(request[CWF.slots].toJsonMapOrEmpty())
        val dryRun = dryRunOf(request)
        val result = ClientWorkflowEdit.save(c, client, slots, expectedModeOf(request), gate, visibility, dryRun)
        editorSaveResult(c, client, result.configName, CWF.slots to result.slots.toInfo(), result.mode, result.issues, result.draftImpact)
            .markedDryRun(dryRun)
    }

    // --- a workflow's parameters: a normal one's time windows, and who sees any (issues #1121, #1356, #1384) ---
    type(CWF.paramsResultTypeName) {
        type = SCT.kObject
        description = "What setting a workflow's parameters did (issues #1356, #1384): the parameters as the client or sandbox now runs them."
        property(CLD.client, "The client or sandbox they were set in.", required = true)
        property(CWF.params, "The workflow's parameters now, with their earlier settings.", required = true) { ref(CWF.paramsTypeName) }
        formStatesAutoProperty()
        property(CFEP.dryRun, "Present and true for a dry run (issue #1766): nothing was saved, and the parameters are as they would be.") {
            type = SCT.boolean
        }
    }

    generalEndpoint(
        UADEP.clientWorkflowParams,
        "Changes the parameters of one of a client's workflows (issues #1356, #1384, #1386, #1635) -- `${WFP.windows}`, " +
            "a normal workflow's time windows: `${WFD.lifetime}`, `${WFD.relevancy}` and `${WFD.engagement}`, each a " +
            "half-open `{start, end}` of moments, either bound optional; `${WFP.visibility}`, who sees a workflow of any " +
            "kind: `{${WFP.mode}, ${WFP.labels}}`; and `${WFP.enabled}`, whether a normal workflow is turned on: turned " +
            "off, it is as if not configured, its stored data kept -- in the client or sandbox named, whoever declared the " +
            "workflow. Each " +
            "parameter in `${WFP.params}` becomes the scope's own, and each named in `${WFP.unset}` follows its fallback " +
            "again; any other is left as it is. In force at once, with no draft and no publish; what they replace is " +
            "kept among the earlier settings. A change that would, now, freeze or hide forms engaged with the workflow -- " +
            "turning it off hides them -- " +
            "or take one out of its owner's sight, is refused with the impact report unless the impact is acknowledged. " +
            "With dryRun true (issue #1766), checked so and not saved: the parameters as they would then be.",
        HttpMethod.POST,
        outputRef = CWF.paramsResultTypeName,
        needsClientConfig = true,
        inputFields = {
            overseenClientField(CLD.client)
            field(WFD.workflowId, "The workflow.", required = true)
            field(WFP.params, "The parameters to set here; one set empty is no limits.") { type = SCT.kObject }
            field(WFP.unset, "The parameters to stop setting here, by key, so each follows its fallback again.") {
                type = SCT.array
                items { type = SCT.string }
            }
            field(
                IMP.acknowledgeImpact,
                "Save although forms engaged with the workflow would be frozen, hidden, or out of their owners' sight; " +
                    "without it, such a save is refused with the impact report.",
            ) { type = SCT.boolean }
            dryRunField()
        },
    ) { c, request ->
        val client = overseenClient(c, request[CLD.client].toOptStr())
        val gate = if (request[IMP.acknowledgeImpact] == true) ImpactGate.acknowledged else ImpactGate.refuse
        val params = try {
            WfParams.fromInfo(request[WFP.params])
        } catch (e: KdrException) {
            throw KdrException.mkInput("The parameters do not read: ${e.message}")
        }
        val unset = request[WFP.unset].toJsonListOfStrings().toSet()
        val dryRun = dryRunOf(request)
        val resolved = ClientWorkflowEdit.saveParams(c, client, request[WFD.workflowId].toOptStr().orEmpty(), params, unset, gate, dryRun)
        mapOf(CLD.client to client, CWF.params to ClientWorkflowEdit.paramsInfo(c, resolved)).withFormStatesAuto(c).markedDryRun(dryRun)
    }

    // --- removing a workflow made from a template (issue #1346) ---
    type(CWF.removeResultTypeName) {
        type = SCT.kObject
        description = "What removing a workflow made from a template did (issue #1346)."
        property(CLD.client, "The client.", required = true)
        property(CWF.configName, "The stored configuration the workflow was in.", required = true)
        property(WFD.workflowId, "The workflow removed.", required = true)
        saveOutcomeFields()
        draftImpactField()
    }

    generalEndpoint(
        UADEP.clientWorkflowRemove,
        "Removes one of a client's workflows made from a template (issue #1346), from the stored configuration holding " +
            "it. Then as every editor's save. A live removal of a workflow forms take part in is refused with the impact " +
            "report unless the impact is acknowledged. From a sandbox, a draft of its client's (issue #1358). Refused for a " +
            "workflow written whole or not stored by the client. With dryRun true (issue #1766), checked as the removal " +
            "would be and not stored.",
        HttpMethod.POST,
        outputRef = CWF.removeResultTypeName,
        needsClientConfig = true,
        inputFields = {
            overseenClientField(CLD.client)
            field(WFD.workflowId, "The workflow to remove.", required = true)
            field(
                IMP.acknowledgeImpact,
                "Remove it although forms take part in it; without it, such a removal is refused with the impact report.",
            ) { type = SCT.boolean }
            expectedModeField()
            dryRunField()
        },
    ) { c, request ->
        val client = overseenClient(c, request[CLD.client].toOptStr())
        val gate = if (request[IMP.acknowledgeImpact] == true) ImpactGate.acknowledged else ImpactGate.refuse
        val workflowId = request[WFD.workflowId].toOptStr().orEmpty()
        val dryRun = dryRunOf(request)
        val result = ClientWorkflowEdit.remove(c, client, workflowId, expectedModeOf(request), gate, dryRun)
        editorSaveResult(c, client, result.configName, WFD.workflowId to workflowId, result.mode, result.issues, result.draftImpact)
            .markedDryRun(dryRun)
    }
}
