package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.timed
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEdit
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraEntryRules
import com.dynamicruntime.common.gedra.GedraPatchTarget
import com.dynamicruntime.common.gedra.GedraService
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.gedra.entryDataOf
import com.dynamicruntime.common.gedra.keepPaths
import com.dynamicruntime.common.gedra.namesField

/**
 * Saves the entries a workflow task collected (issue #535) -- the guarded write the creation page posts to.
 *
 * The two kinds of "no" are kept apart, deliberately:
 *  - A **mistake** is a loud [KdrException] (a 400): an unknown task or save, a save kind this batch does not
 *    support, or an entry whose trait the task never declared. These are programming or client errors, not a
 *    person's incomplete form, and a caller cannot make progress by "trying harder".
 *  - An **incomplete form** is a *result*, not an error: [WSF.saved] false with [WSF.unmetTraits] naming the
 *    required traits no entry satisfied. That is the soft-validation seam `docs/design/gedra/entry.md` draws ("Changing
 *    a gedra: the patch") -- the gate stops the save without failing the call, and it says exactly what to go fill in.
 *
 * A `create` save makes the gedra ([GedraDataService.createGedra]), stamping the workflow reference under
 * `creationWorkflowId`, and answers with the stored row the way `formDoc/create` does -- under [WSF.item]. An `edit`
 * save (a core details workflow, issue #658) updates an existing form named by [gedraId] and answers with only that id:
 * like a patch, it says the form's state may have moved rather than carrying it (issue #827), and a page re-reads the
 * workflow view to show what the save changed. Only `create` and `edit` exist as save kinds; the `when` on [WfSaveKind]
 * covers both, so a later kind (submit/approve/export) is a **compile error** until it is handled here -- which is what
 * keeps a new kind from silently behaving as an unintended write, without a runtime "unknown kind" branch.
 */
fun saveWorkflow(
    cxt: KdrCxt,
    declared: WfDeclared,
    taskId: String,
    saveId: String,
    sent: List<Map<String, Any?>>,
    gedraId: String? = null,
    /** An edit save's check on the form, run under its lock before the write (issue #856); see [GedraPatchTarget.underLock]. */
    underLock: ((GedraDataRow, List<Map<String, Any?>>) -> Unit)? = null,
    /** By trait id, the fields the page saving has controls for, which an edit save writes and no others; see [GDF.pageFields]. */
    pageFields: Map<String, Set<String>> = emptyMap(),
): Map<String, Any?> {
    // Its steps are timed (issue #1990), under a request's timer when it has one.
    // Each entry is sent whole, so it is as its trait's type takes it (issue #2113), with the defaults it leaves out (issue
    // #2087), before anything reads it, whichever endpoint took it: an edit save finds the stored entry by its key.
    val entries = cxt.timed("workflow.coerce") {
        GedraEntryRules.coerceEntries(cxt, GedraDataType.formDoc, sent)
    }
    val (found, ofType) = cxt.timed("workflow.task") { saveTaskOf(cxt, declared, taskId, entries, gedraId) }
    val save = found.save(saveId)
        ?: throw KdrException.mkInput("Task '$taskId' of '${declared.ref}' has no save '$saveId'.")
    // A new form may not hold a trait whose write rule it cannot meet (issue #2065), so a create asks for none, as its page
    // draws none -- and one sent anyway is refused in the rule's words, not as a trait the task does not collect.
    // Nor one its maker may not read (issue #2077).
    val task = if (save.kind == WfSaveKind.create) {
        TraitWriteRules.requireAtCreation(cxt, cxt.client, entries)
        TraitReadRules.requireAtCreation(cxt, cxt.client, entries)
        found.withoutTraits(
            TraitWriteRules.unmetAtCreation(cxt, cxt.client).map { it.traitId }.toSet() + TraitReadRules.hiddenAtCreation(cxt, cxt.client),
        )
    } else {
        found
    }

    // A mistake, not a soft outcome: an entry naming a trait the task does not collect is a client error, so
    // it is refused loudly rather than folded into the completeness reasons. Applies to every save kind.
    val declaredTraits = task.savedTraitIds.toSet()
    entries.mapNotNull { it[GE.traitId].toOptStr() }.firstOrNull { it !in declaredTraits }?.let {
        // One the task lists and only shows (issue #2071), whether or not the form has a value for it.
        if (task.trait(it) != null) {
            throw KdrException.mkInput(
                "Task '$taskId' shows the trait '$it' read-only, once it has a value, and does not save it$ofType. " +
                    "Change it through the workflow that collects it.",
            )
        }
        throw KdrException.mkInput("Task '$taskId' does not collect the trait '$it'$ofType.")
    }
    // What this workflow's form asks for beyond the schema (issue #1022): refused here as the page refuses it, so a
    // call made around the page is held to the same form. Never asked of a general data edit.
    cxt.timed("workflow.formRules") {
        WorkflowFormRules.requireMet(cxt, declared, declaredTraits, entries, create = save.kind == WfSaveKind.create)
    }

    // And again as it will be stored (issue #2111), for the fields whose place a value the write computes decides.
    val checkWritten = { written: List<Map<String, Any?>> ->
        WorkflowFormRules.requireMetAsWritten(cxt, declared, declaredTraits, written, create = save.kind == WfSaveKind.create)
    }

    return when (save.kind) {
        WfSaveKind.create -> {
            // A create makes a new form (issue #817): one named by id is a caller mistake -- a creation workflow
            // opened against an existing form -- and ignoring the id would quietly make a second form.
            if (gedraId != null) {
                throw KdrException.mkInput(
                    "Save '$saveId' of task '$taskId' creates a new form, so it takes no ${GDF.gedraId}; " +
                        "an existing form is changed by an edit save.",
                )
            }
            // The gate: a required trait with no entry present is not an error, it is an unfinished form.
            val unmet = WfEngine.missingTraits(task.requiredTraitIds, entries)
            if (unmet.isNotEmpty()) {
                return linkedMapOf<String, Any?>(WSF.saved to false, WSF.unmetTraits to unmet)
            }
            val row = GedraDataService.get(cxt)
                .createGedra(cxt, GedraDataType.formDoc, entries, creationWorkflowId = declared.ref, checkWritten = checkWritten)
            // What its maker may read of it (issue #2077).
            val item = cxt.timed("workflow.result") { TraitReadRules.shown(cxt, row).toJsonMap() }
            linkedMapOf<String, Any?>(WSF.saved to true, WSF.item to item)
        }
        WfSaveKind.edit -> editForm(cxt, declared, gedraId, entries, pageFields, underLock, checkWritten)
    }
}

/**
 * The task [taskId] of [declared] as this save finds it: for one that collects its form's type's traits (issue #1903), as
 * it is for the type among the [entries] being saved, if they set one, else the form's stored one -- so choosing a type and
 * filling in its traits is one save. The stored type is read before the write's lock, which costs nothing: a trait the
 * form's type no longer lists is still valid on the form. With it, what a refusal of a trait the task does not collect adds:
 * which form it was judged for.
 */
private fun saveTaskOf(
    cxt: KdrCxt,
    declared: WfDeclared,
    taskId: String,
    entries: List<Map<String, Any?>>,
    gedraId: String?,
): Pair<WfTask, String> {
    val task = declared.def.task(taskId)
        ?: throw KdrException.mkInput("Workflow '${declared.ref}' has no task '$taskId'.")
    if (!task.ftypeTraits) return task to ""
    val saysType = entries.any { it[GE.traitId].toOptStr() == GT.ftype }
    // Out of the caller's reach is the write's to refuse, so a form not found here is one of no type.
    val judged = if (saysType || gedraId == null) {
        entries
    } else {
        GedraDataService.get(cxt).queryGedra(cxt, gedraId, GedraDataType.formDoc, ReadScopeRules.forCaller(cxt))?.entries.orEmpty()
    }
    val resolved = declared.forForm(cxt, cxt.client, judged)
    // Itself only for a form of no type, or of one the client does not define.
    val ofType = if (resolved === declared) " for a form with no type" else " for a form of this type"
    return (resolved.def.task(taskId) ?: task) to ofType
}

/**
 * A core details workflow's `edit` save (issue #658): fold the collected entries into the existing form.
 *
 * There is **no completeness gate** here, unlike a create: a core details workflow may be saved part-finished, and its
 * incompleteness is recorded as state (for the CTA), not refused -- so this always saves. Each collected trait
 * is replaced wholesale ([GedraEditAction.addOrReplace]) with what the task supplied, through the ordinary
 * patch fold, so client-scope and validation are the patch endpoint's, unchanged -- except a trait whose form shows
 * only the fields its layout lists (`authoritative`, issue #1071): that form's answers are **merged** over the stored
 * entry, the fields it shows written and every other one left as stored, so workflows filling different parts of one
 * form leave each other's answers alone; a field it does not show is refused. The same goes for a trait the page saving
 * says it has only some fields of ([pageFields], issue #2140), a site's own markup: those are written, within the layout's
 * list where it has one, and whatever else its entry holds is the page's copy of what is stored, and is not. A field kept
 * that the page's answers rule out is dropped ([GedraEdit.dropsRuledOut]), since the page has no control to clear it with.
 * The merged entry is validated whole, the save answering for the problems it causes (issue #2139): one in a field it left
 * as stored is not its own.
 * The form's derived core details state is recomputed by the patch's own post-write hook (issue #675), inside the
 * same transaction, so this does not recompute it explicitly. It answers with the form's id and nothing of its data (issue #827): the view
 * is the one place a page reads a form's workflow state from, so a save that returned it too would be a second.
 */
private fun editForm(
    cxt: KdrCxt,
    declared: WfDeclared,
    gedraId: String?,
    entries: List<Map<String, Any?>>,
    pageFields: Map<String, Set<String>>,
    underLock: ((GedraDataRow, List<Map<String, Any?>>) -> Unit)?,
    checkWritten: (List<Map<String, Any?>>) -> Unit,
): Map<String, Any?> {
    val fullId = gedraId
        ?: throw KdrException.mkInput("A '${declared.ref}' edit save needs a ${GDF.gedraId}: the form it updates.")
    val svc = GedraDataService.get(cxt)
    val id = GedraService.get(cxt).readId(fullId)
    val scope = ReadScopeRules.forCaller(cxt)
    val traitIds = entries.mapNotNullTo(LinkedHashSet()) { it[GE.traitId].toOptStr() }
    (pageFields.keys - traitIds).firstOrNull()?.let {
        throw KdrException.mkInput("'${GDF.pageFields}' names the fields of '$it', but no entry of it is sent.")
    }
    // A field misnamed would be dropped from the save without a word, so it is refused.
    for ((traitId, fields) in pageFields) {
        val type = GedraEntryRules.dataTypeOf(cxt, GedraDataType.formDoc, traitId) ?: continue
        fields.firstOrNull { !namesField(type, it) }?.let {
            throw KdrException.mkInput(
                "'${GDF.pageFields}' names '$it' of '$traitId', which has no such field. A part of an object is named by its " +
                    "path, 'address.city', and a list is named whole.",
            )
        }
    }
    // The traits whose form shows only the fields its layout lists (issue #1071): a save writes those, and no others.
    val shown = WorkflowFormRules.shownFields(cxt, cxt.client, declared, traitIds)
    val keyOf = GedraEntryRules.pkFieldsOf(cxt, GedraDataType.formDoc)
    val edits = entries.map { entry ->
        val traitId = entry[GE.traitId].toOptStr()
            ?: throw KdrException.mkInput("A core details edit entry has no ${GE.traitId}.")
        // Absent data is not `{}` (issue #818): replacing an entry with nothing would store an empty one. The
        // endpoint's schema check already refuses it over HTTP; this holds for a caller reaching here from code.
        val sent = entryDataOf(
            entry, traitId,
            missingHint = " An edit save replaces each entry with the data it carries; to remove an entry, delete it " +
                "(a patch with ${GedraEditAction.deleteOrNoOp.name}).",
        )
        val page = pageFields[traitId]
        val data = if (page == null) sent else keepPaths(sent, page)
        val form = shown[traitId]
        if (form == null) {
            if (page == null) return@map GedraEdit(GedraEditAction.addOrReplace, traitId, data = data)
            return@map GedraEdit(
                GedraEditAction.addOrMerge, traitId, data = data.withKey(sent, keyOf(traitId)), owns = page, dropsRuledOut = true,
            )
        }
        // A field the form does not show is not this save's to write. A derived one is the server's, dropped as it
        // always is, so it is let through to be.
        val outside = data.keys.filter { it !in form.fields && form.type.properties[it]?.valueType?.derived != true }
        if (outside.isNotEmpty()) {
            throw KdrException.mkInput(
                "This form does not show ${outside.joinToString(", ") { "'$it'" }} of '$traitId', so its save does not " +
                    "write ${if (outside.size == 1) "it" else "them"}. It shows ${form.fields.joinToString(", ") { "'$it'" }}; " +
                    "change another field through the form that shows it.",
            )
        }
        // Merged over what is stored: the fields this form shows are its answers -- one not sent was left empty -- and
        // every other field is another form's, kept as it is.
        val owns = page?.filterTo(HashSet()) { it.substringBefore('.') in form.fields } ?: form.fields
        GedraEdit(
            GedraEditAction.addOrMerge, traitId, data = data.withKey(sent, keyOf(traitId)), owns = owns, dropsRuledOut = page != null,
        )
    }
    svc.patchGedras(cxt, mapOf(GedraDataType.formDoc to listOf(GedraPatchTarget(id, edits, underLock, checkWritten))), scope)
    return linkedMapOf<String, Any?>(WSF.saved to true, GDF.gedraId to id.fullId)
}

/** This part of an entry's data with the values of its key, [keyFields], from the data [sent]: what names the entry it edits. */
private fun Map<String, Any?>.withKey(sent: Map<String, Any?>, keyFields: List<String>): Map<String, Any?> =
    sent.filterKeys { it in keyFields } + this
