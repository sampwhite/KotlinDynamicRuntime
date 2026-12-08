package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.datafile.DataFileLinks
import com.dynamicruntime.common.datafile.DataFileService
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.StreamedContent
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * A form as a site's page shows it (issue #2034), from [SiteForms.ofTypes]: its [row], the data of the traits the
 * endpoint named that it holds ([traits], each trait's id to its data), and the approvals that count ([approvals], as
 * [formApprovals] gives them). [toMap] is the shape the embed script gives a visitor's own forms ([SFORM]), without the
 * client and the columns: an endpoint answering a site's visitors answers for one client, and its own columns.
 */
class SiteForm(val row: GedraDataRow, val traits: Map<String, Map<String, Any?>>, val approvals: List<Map<String, Any?>>) {
    /** The form's id. */
    val id: String get() = row.gedraId.fullId

    /** The data of [traitId], empty when the form does not hold it or the endpoint did not name it. */
    fun data(traitId: String): Map<String, Any?> = traits[traitId].orEmpty()

    /** Whether the task [taskId] (or `<task>.<step>`) of [workflowId] has an approval that counts. */
    fun isApproved(workflowId: String, taskId: String): Boolean =
        approvals.any { it[SFORM.workflow] == workflowId && it[SFORM.task] == taskId }

    /** The form as an endpoint answers it, of the type [SiteForms.formType]. */
    fun toMap(): Map<String, Any?> = linkedMapOf(
        SFORM.id to id,
        SFORM.createdAt to row.createdAt,
        SFORM.updatedAt to row.updatedAt,
        SFORM.traits to traits,
        SFORM.approvals to approvals,
    )
}

/**
 * What an endpoint answering a site's anonymous visitors needs (issue #2034), written once: the forms of some ftypes,
 * and a file one of them names. Each such endpoint acts as a service principal (`actsAs`, issue #2033) and is short
 * explicit code, whose filter -- which forms, which traits, which files -- is fixed in it; these read as whoever [KdrCxt]
 * holds, and are the parts every one of them shares.
 *
 * ```kotlin
 * val talks = SiteForms.ofTypes(c, setOf("talk"), setOf("talk"))
 *     .filter { it.isApproved("review", "accept") && it.data("talk")["public"] == true }
 *     .sortedBy { it.data("talk")["at"].toString() }
 * ```
 *
 * Theme: #SVCPR.
 */
object SiteForms {
    /** The schema module holding [formType]. */
    const val namespace = "kdr.siteForm"

    /** The type of a form as [SiteForm.toMap] answers it, for an endpoint's `outputRef`. */
    const val formType = "$namespace.Form"

    /** The type of one of a form's approvals. */
    const val approvalType = "$namespace.Approval"

    /**
     * The live forms of [ftypes] that [cxt]'s caller may read, with the data of [traits] and their approvals, most
     * recently written first: on the forms listing's own path ([GedraDataService.listGedras]), so the read scope applies
     * as for any reader, and the state as a caller is shown it. Every form of the types is read, so an endpoint filters
     * and orders them in code.
     *
     * Refuses an ftype the client does not define, and one that does not say who may set it (`setWhen`): a type anyone
     * who writes a form may set it to would let anyone make their form one an endpoint answers to everyone.
     */
    fun ofTypes(cxt: KdrCxt, ftypes: Set<String>, traits: Set<String>): List<SiteForm> {
        if (ftypes.isEmpty()) throw KdrException("A site's forms are those of some ftypes; none was named.")
        val defined = FTypeService.get(cxt).forClient(cxt.client)
        for (ftype in ftypes) {
            val type = defined[ftype] ?: throw KdrException("The client '${cxt.client}' has no form type '$ftype'.")
            if (type.setWhen == null) {
                throw KdrException(
                    "The form type '$ftype' of '${cxt.client}' does not say who may set it (setWhen), so anyone writing a " +
                        "form could make theirs one a site shows to everyone.",
                )
            }
        }
        val scope = ReadScopeRules.forCaller(cxt)
        val data = GedraDataService.get(cxt)
        val rows = data.listGedras(cxt, GedraDataType.formDoc, scope, Int.MAX_VALUE, rowFilter = { ftypeOf(it.entries) in ftypes }).rows
        val states = data.readShownStates(cxt, rows, scope)
        return rows.map { row ->
            val shown = row.entries.mapNotNull { entry ->
                entry[GE.traitId].toOptStr()?.takeIf { it in traits }?.let { it to entry[GE.data].toJsonMapOrEmpty() }
            }.toMap()
            SiteForm(row, shown, formApprovals(states[row.gedraId.fullId].orEmpty()))
        }
    }

    /**
     * The content of the data file [fileId] when one of [forms] names it in one of [traits] (`/files/usedBy`'s check,
     * narrowed), sent a range at a time with its type and caching headers, as `/files/content` sends it. Otherwise a
     * 404, the same as for a file that does not exist, so whether a file exists is told to nobody the forms do not show
     * it to.
     */
    fun file(cxt: KdrCxt, fileId: String, forms: Collection<SiteForm>, traits: Set<String>): StreamedContent {
        val row = DataFileLinks.namedByOneOf(cxt, fileId, forms.mapTo(HashSet()) { it.id }, traits)
            ?: throw KdrException("There is no such file.", code = EXC.notFound)
        return DataFileService.contentOf(cxt, row)
    }
}

/** [SiteForms.formType] and its approval, on every kind of node, for an endpoint's `outputRef`. */
fun siteFormSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, SiteForms.namespace) {
    type("Approval") {
        type = SCT.kObject
        description = "An approval that counts: given in the form's current time in the workflow."
        property(SFORM.workflow, "The workflow it was given in.", required = true)
        property(SFORM.task, "The approval task, or `<task>.<step>` for a step of an ordered one.", required = true)
        property(SFORM.approvedAt, "When it was given.") { dateTime() }
    }
    type("Form") {
        type = SCT.kObject
        description = "A form as a site's page shows it: the traits the endpoint names, and its approvals."
        property(SFORM.id, "The form's id.", required = true)
        property(SFORM.createdAt, "When it was created.", required = true) { dateTime() }
        property(SFORM.updatedAt, "When it was last written.", required = true) { dateTime() }
        property(SFORM.traits, "Each trait the endpoint names that the form holds, by its id, to its data.", required = true) {
            mapOfValues { type = SCT.kObject }
        }
        property(SFORM.approvals, "The approvals that count, in each workflow the form is in.", required = true) {
            type = SCT.array
            items { ref("Approval") }
        }
    }
}
