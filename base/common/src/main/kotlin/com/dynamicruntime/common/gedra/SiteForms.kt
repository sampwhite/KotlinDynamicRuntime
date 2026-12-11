package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.datafile.DataFileLinks
import com.dynamicruntime.common.datafile.DataFileService
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.TraitReadRules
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
 * holds, within the client it acts in, and are the parts every one of them shares.
 *
 * The filter is a predicate over a [SiteForm], so the listing and the file agree on which forms are shown:
 *
 * ```kotlin
 * fun isShown(form: SiteForm) = form.isApproved("review", "accept") && form.data("talk")["public"] == true
 * val talks = SiteForms.ofTypes(c, setOf("talk"), setOf("talk")).filter(::isShown).sortedBy { it.data("talk")["at"].toString() }
 * val slides = SiteForms.file(c, fileId, setOf("talk"), setOf("talk"), ::isShown)
 * ```
 *
 * A filter that reads a trait other than the one a file is named in names it to [file] as well, in `filterTraits`.
 *
 * Theme: #SVCPR.
 */
@Suppress("ConstPropertyName")
object SiteForms {
    /** The schema module holding [formType]. */
    const val namespace = "kdr.siteForm"

    /** The type of a form as [SiteForm.toMap] answers it, for an endpoint's `outputRef`. */
    const val formType = "$namespace.Form"

    /** The type of one of a form's approvals. */
    const val approvalType = "$namespace.Approval"

    /**
     * The live forms of [ftypes] that [cxt]'s caller may read in the client it acts in, with the data of [traits] and
     * their approvals, most recently written first: on the forms listing's own path ([GedraDataService.listGedras]), so
     * the read scope applies as for any reader, and the state as a caller is shown it. Every form of the types is read,
     * so an endpoint filters and orders them in code.
     *
     * Refuses what [requireNamed] refuses.
     */
    fun ofTypes(cxt: KdrCxt, ftypes: Set<String>, traits: Set<String>): List<SiteForm> {
        requireNamed(cxt, ftypes, traits)
        val scope = clientScope(cxt)
        val rows = GedraDataService.get(cxt).listGedras(
            cxt, GedraDataType.formDoc, scope, Int.MAX_VALUE, rowFilter = { isOfTypes(cxt, it, ftypes) },
        ).rows
        return siteForms(cxt, rows, traits, scope)
    }

    /**
     * The content of the data file [fileId] when a form [ofTypes] would answer, and that [shown] keeps, names it in one
     * of [traits] (`/files/usedBy`'s check, narrowed), sent a range at a time with its type and caching headers, as
     * `/files/content` sends it. Otherwise a 404, the same as for a file that does not exist, so whether a file exists is
     * told to nobody the forms do not show it to.
     *
     * Only the forms that link the file are read and judged, not every form of the types: a player asks for a video a
     * range at a time, each a request of its own. [shown] is the endpoint's filter, the one its listing applies. The forms
     * it judges hold the data of [traits] and of [filterTraits], the traits it reads beside those (issue #2080): whether
     * a video is released, when its file is in a clip. A file named only in one of [filterTraits] is still not served.
     */
    fun file(
        cxt: KdrCxt, fileId: String, ftypes: Set<String>, traits: Set<String>, shown: (SiteForm) -> Boolean,
        filterTraits: Set<String> = emptySet(),
    ): StreamedContent {
        val read = traits + filterTraits
        requireNamed(cxt, ftypes, read)
        val row = DataFileLinks.fileNamedBy(cxt, fileId, traits) { holders ->
            siteForms(cxt, holders.filter { isOfTypes(cxt, it, ftypes) }, read, clientScope(cxt)).any(shown)
        }?.takeIf { it.client == cxt.client } ?: throw KdrException("There is no such file.", code = EXC.notFound)
        return DataFileService.contentOf(cxt, row)
    }

    /**
     * Refuses, as a fault of the endpoint's code:
     *
     * - no ftype;
     * - an ftype the client does not define;
     * - one that does not say who may set it (`setWhen`), since a type anyone may set would let anyone who writes a form
     *   make theirs one an endpoint answers to everyone;
     * - a trait the client's forms do not have, which would otherwise read as data nobody filled in;
     * - a trait keyed by a primary key, which a form may hold several entries of, where a site form has one per trait.
     */
    private fun requireNamed(cxt: KdrCxt, ftypes: Set<String>, traits: Set<String>) {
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
        val union = GedraDataService.get(cxt).entryUnion(cxt, cxt.client, GedraDataType.formDoc)
        for (trait in traits) {
            if (union?.variants?.byValue?.get(trait) == null) {
                throw KdrException("The forms of '${cxt.client}' have no trait '$trait'.")
            }
            if (traitKeyIn(union, trait).isNotEmpty()) {
                throw KdrException(
                    "The trait '$trait' of '${cxt.client}' has a primary key, so a form may hold several of it; a site's " +
                        "form shows one entry of each trait.",
                )
            }
        }
    }

    /** The caller's read scope within the client it acts in: one who may read every client reads only this one here. */
    private fun clientScope(cxt: KdrCxt): ReadScope =
        ReadScopeRules.forCaller(cxt).takeUnless { it.isUnrestricted } ?: ReadScope.ofClient(cxt.client)

    private fun isOfTypes(cxt: KdrCxt, row: GedraDataRow, ftypes: Set<String>): Boolean =
        row.client == cxt.client && row.kind == GedraDataType.formDoc && ftypeOf(row.entries) in ftypes

    /**
     * [rows] as site forms: the data of [traits] they hold that the caller may read (a trait's read rule), and their
     * approvals, from their state read in [scope].
     */
    private fun siteForms(cxt: KdrCxt, rows: List<GedraDataRow>, traits: Set<String>, scope: ReadScope): List<SiteForm> {
        if (rows.isEmpty()) return emptyList()
        val states = GedraDataService.get(cxt).readShownStates(cxt, rows, scope)
        // As the caller may be given each form (issue #2078): without a trait its read rule hides from them, as a file the
        // trait links is not served to them either ([file]). Theme: #RDRUL.
        val reader = TraitReadRules.Reader(cxt, scope)
        return rows.map { row ->
            val shown = reader.shown(row).entries.mapNotNull { entry ->
                entry[GE.traitId].toOptStr()?.takeIf { it in traits }?.let { it to entry[GE.data].toJsonMapOrEmpty() }
            }.toMap()
            SiteForm(row, shown, formApprovals(states[row.gedraId.fullId].orEmpty()))
        }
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
