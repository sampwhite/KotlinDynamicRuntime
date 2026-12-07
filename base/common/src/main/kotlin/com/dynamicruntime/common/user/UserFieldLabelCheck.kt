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
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser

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
