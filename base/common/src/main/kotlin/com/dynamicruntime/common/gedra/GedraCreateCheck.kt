package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.workflow.WfRef

/**
 * What a [GedraCreateCheck] is handed about a gedra about to be made (issue #2114): the [client] it is made in, the
 * [userId] that will own it, its [kind], and its [entries] as they will be stored -- after every save-time function and
 * `g-onWrite`. A field a counter fills that the entries leave out is still empty, since its id is issued only once nothing
 * can refuse the create (issue #1852). [creationWorkflowId] names the creation workflow that makes it, when one does, and
 * [imported] marks a document of an import, with [earlierInImport] the entries of the import's documents validated before
 * it, which are not stored yet: a check comparing with the owner's stored forms compares with these too.
 * [ftype] is the form type its entries name, if any.
 */
class GedraCreation(
    val client: String,
    val userId: Long,
    val kind: GedraDataType,
    val entries: List<Map<String, Any?>>,
    val creationWorkflowId: WfRef?,
    val imported: Boolean,
    val earlierInImport: List<List<Map<String, Any?>>> = emptyList(),
) {
    val ftype: String? by lazy { ftypeOf(entries) }
}

/**
 * A component-registered check on a gedra **about to be created** (issue #2114), the counterpart of a [GedraWriteGuard],
 * which sees only an existing gedra's edits and deletion. It refuses by throwing a `KdrException` -- `mkInput`, a 400,
 * whose message the person sees where they pressed Create -- and nothing is written.
 *
 * It runs on **every path that makes a gedra**, since they all store through one place: a create, a workflow's creation
 * save, a create on another user's behalf, and an import. An import asks it twice for each document: once while the import
 * validates, with the documents before it ([GedraCreation.earlierInImport]), so a refusal leaves no document of it
 * written; and again as each is written. A check must therefore have no effect of its own.
 *
 * It runs **before the create's transaction**, as the plan's form limit does: a new gedra's lock is on an id just minted,
 * which serializes nothing, so running inside it would add no guarantee. Two creates at once may both pass a check that
 * compares one with the other; one that must hold across them needs a lock of its own.
 *
 * [featureName], when set, limits it to the clients that list that name in `testFeatures` on a test instance, as a
 * [GedraStateDeriver]'s does, so a demonstration check touches no other client. Registered through
 * `SchemaCollector.addCreateCheck`.
 */
fun interface GedraCreateCheck {
    /** Throws to refuse [creation]. Bound to its owner: `cxt.client` and `cxt.userId` are the new gedra's. */
    fun check(cxt: KdrCxt, creation: GedraCreation)

    val featureName: String? get() = null
}
