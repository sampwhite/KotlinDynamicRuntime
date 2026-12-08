package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.gedra.workflow.CFU
import com.dynamicruntime.common.gedra.workflow.UIF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.util.toOptStr

/**
 * Holds the labels a client's user fields require (`g-userLabels`, issue #1937) to the labels the client suggests, as a
 * `userHasLabel` function's label is held (issue #786): a field requiring a label the client does not suggest is
 * reported. A templated label (`region-${region}`) is expanded over the choices of the fields it reads
 * ([UserFieldLabels.expand]) and each label it can come to is held to them; one reading a field with no closed list of
 * choices cannot be expanded, and is not checked. A template reading a field its trait does not have is reported too,
 * since it could never be worked out, and the field would name nobody.
 *
 * Only the bundles of a client with a definition here are judged: a global trait is shared, and has no one client's
 * list to be held to. [clientDefOf] and [storeOf] are the node's, unless a trial (issue #843) supplies the candidate's.
 * The field is kept whatever is found: a label nobody has been given yet is no fault in the form.
 */
fun checkUserFieldLabels(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    issues: MutableList<GedraConfigIssue>,
    onlyClient: String?,
    clientDefOf: (String) -> ClientDef?,
    storeOf: (String) -> KdrSchemaStore,
) {
    for (bundle in configs.configs) {
        val client = bundle.gedraId.client
        if (client == GID.globalClient || (onlyClient != null && client != onlyClient) || bundle.traits.isEmpty()) continue
        val suggested = clientDefOf(client)?.userLabels?.toSet() ?: continue
        val store = storeOf(client)
        for (trait in bundle.traits.values) {
            val data = store.types[trait.typeName]?.properties?.get(GE.data)?.valueType ?: continue
            // A list of who wrote the entry is filled only as a field of the trait's own (issue #1937): one inside
            // another field would stay empty.
            for (path in nestedWritersOf(data)) {
                val where = "Field '$path' of trait '${trait.traitId}' (client '$client', config '${bundle.name}')"
                val issue = bundle.issue(
                    "$where has '${SCH.writers}' inside another field; only a field of the trait's own is filled with who " +
                        "wrote it, so this one would stay empty.",
                    "Keeping the field as it is.", GCEL.type, trait.typeName,
                )
                reportConfigProblem(cxt, issue, issues)
            }
            for ((path, field) in userFieldsOf(data)) {
                if (field.userLabels.isEmpty()) continue
                val where = "User field '$path' of trait '${trait.traitId}' (client '$client', config '${bundle.name}')"
                val problems = labelProblems(field.userLabels, data, suggested)
                for (problem in problems) {
                    val issue = bundle.issue("$where $problem", "Keeping the field as it is.", GCEL.type, trait.typeName)
                    reportConfigProblem(cxt, issue, issues)
                }
            }
        }
    }
}

/**
 * Holds the user field a workflow function reads (issue #1937) -- `userInField`'s and `ctaFilterByUser`'s `trait` and
 * `valuePath` -- to one the trait has: a user field, or a list of them. A path naming nothing, or a field of another kind,
 * would find no users, and fail open: a `userInField` fact holding for nobody lets an assessor approve their own work, as
 * `~isAssessor` then admits everyone. Reported, so a write through the endpoints is refused by its trial, and kept, as
 * a trait's issues are. A trait the client does not have is the resolution pass's to report.
 */
fun checkUserFieldReads(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    issues: MutableList<GedraConfigIssue>,
    onlyClient: String?,
    storeOf: (String) -> KdrSchemaStore,
) {
    val readers = mapOf(UIF.fn to Pair(UIF.trait, UIF.valuePath), CFU.fn to Pair(CFU.trait, CFU.valuePath))
    for (bundle in configs.configs) {
        val client = bundle.gedraId.client
        if (client == GID.globalClient || (onlyClient != null && client != onlyClient) || bundle.workflows.isEmpty()) continue
        val store = storeOf(client)
        val traits = configs.traitsFor(client).associateBy { it.traitId }
        for (def in bundle.workflows.values) {
            for (task in def.tasks) {
                for (usage in task.functionUsages) {
                    val (traitKey, pathKey) = readers[usage.fn] ?: continue
                    val traitId = usage.initData[traitKey].toOptStr() ?: continue
                    val path = usage.initData[pathKey].toOptStr() ?: continue
                    val trait = traits[traitId] ?: continue
                    val data = store.types[trait.typeName]?.properties?.get(GE.data)?.valueType ?: continue
                    val field = fieldAtPath(data, path)
                    if (field != null && (field.isUser() || field.itemType?.isUser() == true)) continue
                    val what = if (field == null) "which the trait has no field at" else "which is not a user field or a list of them"
                    val issue = bundle.issue(
                        "Workflow '${def.workflowId}' in client '$client' has function '${usage.fn}' on task '${task.id}' reading " +
                            "'$path' of trait '$traitId', $what. It would find nobody there.",
                        "Keeping the function; it finds no users until the path names a user field.",
                        GCEL.function, "${def.workflowId}/${usage.fn}",
                    )
                    reportConfigProblem(cxt, issue, issues)
                }
            }
        }
    }
}

/**
 * What is wrong with [labels], the labels a user field of [data] requires, given the client's [suggested] labels:
 * each as the rest of a sentence about the field. Empty when nothing is.
 */
internal fun labelProblems(labels: List<String>, data: SchType, suggested: Set<String>): List<String> = buildList {
    val choices = LinkedHashMap<String, List<String>>()
    for (path in UserFieldLabels.paths(labels)) {
        val read = fieldAtPath(data, path)
        if (read == null) {
            add("has a label in '${SCH.userLabels}' reading '$path', which its trait has no field at. It could never be worked out.")
            continue
        }
        read.options?.takeIf { !read.openOptions }?.let { options -> choices[path] = options.map { it.value } }
    }
    if (isNotEmpty()) return@buildList
    val possible = UserFieldLabels.expand(labels, choices) ?: labels.filterNot(UserFieldLabels::isTemplate).toSet()
    val unsuggested = possible.filterNot { it in suggested }
    if (unsuggested.isNotEmpty()) {
        add("requires user label(s) ${unsuggested.sorted()} the client does not suggest (userLabels).")
    }
}

/** The field at a dotted [path] of [type]'s own fields, through nested objects, or null when it has none there. */
internal fun fieldAtPath(type: SchType, path: String): SchType? =
    path.split('.').fold(type as SchType?) { at, segment -> at?.properties?.get(segment)?.valueType }

/** The dotted paths of the `g-writers` lists [type] holds below its own fields (issue #1937): none is ever filled. */
internal fun nestedWritersOf(type: SchType): List<String> = buildList {
    val above = HashSet<SchType>()
    fun walk(at: SchType, path: String, nested: Boolean) {
        if (nested && at.writers) add(path)
        if (!above.add(at)) return
        for ((name, property) in at.properties) walk(property.valueType, if (path.isEmpty()) name else "$path.$name", path.isNotEmpty())
        at.itemType?.let { walk(it, "$path[]", true) }
        above.remove(at)
    }
    walk(type, "", false)
}

/** Every user field [type] holds, by dotted path (`reviewers[]` for a list's), through nested objects and lists. */
private fun userFieldsOf(type: SchType): List<Pair<String, SchType>> = buildList {
    // The types on the way down, so a type holding itself (through a `$ref`) is walked once on each path.
    val above = HashSet<SchType>()
    fun walk(at: SchType, path: String) {
        if (at.isUser()) add(path to at)
        if (!above.add(at)) return
        for ((name, property) in at.properties) walk(property.valueType, if (path.isEmpty()) name else "$path.$name")
        at.itemType?.let { walk(it, "$path[]") }
        above.remove(at)
    }
    walk(type, "")
}
