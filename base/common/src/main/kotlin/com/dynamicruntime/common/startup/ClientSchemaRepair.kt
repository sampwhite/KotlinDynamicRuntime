package com.dynamicruntime.common.startup

import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.schema.LayoutError
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SchGKeywords
import com.dynamicruntime.common.schema.SchStdKeywords
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.errorContextNames
import com.dynamicruntime.common.schema.errorMessageTemplateProblems
import com.dynamicruntime.common.schema.isNumericType
import com.dynamicruntime.common.schema.layoutFieldProblems
import com.dynamicruntime.common.schema.layoutProblem
import com.dynamicruntime.common.schema.layoutTemplateProblems
import com.dynamicruntime.common.schema.parseTypeLayout
import com.dynamicruntime.common.schema.maxBoundKeyword
import com.dynamicruntime.common.schema.minBoundKeyword
import com.dynamicruntime.common.util.Parsed
import com.dynamicruntime.common.util.Problem
import com.dynamicruntime.common.util.analyzeTemplate
import com.dynamicruntime.common.util.toJsonMap

/**
 * One piece a repair pass removed from a client's type definition (issue #841), and why: what was wrong, and what
 * was dropped so the rest of the definition could stand.
 */
class DefRepair(val message: String, val degradedTo: String)

/**
 * What the keyword repair judges against: the registered options-provider ids, the ones among them a client's
 * stored schema may name (issue #1193), and a check for one `g-visibleWhen` expression (null when sound) -- held by
 * the caller, since only it has the cfact registry.
 */
class DefRepairContext(
    val optionsProviders: Set<String>,
    val storedConfigMayName: Set<String> = emptySet(),
    val visibleWhenProblem: (expression: String) -> String?,
)

/**
 * [body] -- one type a client authored -- with every **keyword-level** fault removed, and what was removed
 * (issue #841). The smallest drop each fault allows, instead of refusing the boot or the reload:
 *
 * - a `g-optionsSource` naming no registered provider (or not an id), or -- in a definition [heldByStoredConfig] --
 *   one stored configuration may not name (issue #1193): the keyword goes, and the field takes free input; one
 *   declared beside `options`: the keyword goes, and the declared options stand;
 * - a `g-visibleWhen` that does not pass [DefRepairContext.visibleWhenProblem], or that gates a **required**
 *   property: the keyword goes, and the field shows for everyone -- acceptable, because the gate controls display,
 *   not access;
 * - a `g-errors` entry keyed by no failure code, or whose template could not render right: that message goes, and
 *   the failure falls back to the validator's own wording;
 * - an unknown `g-` key, or one of ours whose value has the wrong shape ([SchGKeywords], issue #822): the keyword
 *   goes;
 * - a standard keyword this layer reads whose value has the wrong shape ([SchStdKeywords], issue #1053) -- a `type`
 *   that is no type, a `required` that is not a list: the keyword goes, or only the part of it at fault (a property
 *   whose schema is not an object, a `required` entry that is not a name). For most that is how the value was
 *   already read, so the definition validates as it did and now says what is wrong with it; the few that used to
 *   stop the whole type compiling ([SchStdKeywords] names them) now cost the keyword rather than the type.
 *
 * The checks are the boot's own -- the same messages, from the same helpers -- run on the **raw** definition,
 * where a keyword can still be removed; the boot's later passes over the compiled document then find nothing in
 * it. Returns [body] itself (by identity) when nothing was wrong, so an unrepaired alteration is untouched.
 */
fun repairTypeDef(
    where: String,
    body: Map<String, Any?>,
    context: DefRepairContext,
    /**
     * Whether [body] is a client's alteration of a global type (issue #985) -- the one place a `g-merge` directive
     * applies, at its top. Anywhere else the directive is refused like any misplaced keyword.
     */
    altersGlobal: Boolean = false,
    /**
     * Whether [body] is a client's new type declared as an **extension** (issue #990): its top-level `g-extends` names
     * the base, and a `g-merge` there says how its properties merge. Both are read when the extension is resolved.
     */
    extendsBase: Boolean = false,
    /**
     * Whether [body] comes from a client's **stored** configuration (issue #1193), which may name only the options
     * sources registered with `storedConfigMayName` -- a source's own gate is not the caller's, and a stored field is
     * served to whoever is shown the client's forms. Source-declared schema is reviewed with the source it names.
     * Asked only when [body] names a source a stored config may not, since finding the holder is a search.
     */
    heldByStoredConfig: () -> Boolean = { false },
    /**
     * The type [body] alters or extends, as it stands without [body] (issue #1193). A stored definition may name any
     * source this base names **at the same place**: that list already reaches the callers shown the type, so
     * restating it -- to change a field's label, say -- hands them nothing new.
     */
    base: Map<String, Any?>? = null,
): Pair<Map<String, Any?>, List<DefRepair>> {
    val repairs = mutableListOf<DefRepair>()
    val stored by lazy(heldByStoredConfig)

    // Rebuilds as it walks; an unrepaired type is handed back by identity below, so the copies cost nothing
    // that matters. [isSchema] says whether the node is at a place the parser reads as a schema -- the type, a
    // property, an `items`, a map's value schema (`additionalProperties`), a `oneOf` branch. The walk below goes into every map and list, since a `g-` key is ours
    // wherever it turns up; a standard keyword's shape is judged only in a schema, because the same word in a
    // `default`, a `const` or a keyword of the document's own is data (`{"type": "refund"}`), not a keyword.
    // [baseNode] is the node at the same place in [base], walked in step, or null where the base has none.
    fun repairNode(
        at: String,
        node: Map<String, Any?>,
        requiredHere: Boolean,
        isSchema: Boolean,
        baseNode: Map<String, Any?>?,
    ): Map<String, Any?> {
        val out = LinkedHashMap(node)
        if (isSchema) {
            for ((key, value) in node) {
                val problem = SchStdKeywords.problem(at, key, value) ?: continue
                val kept = SchStdKeywords.salvaged(key, value)
                if (kept == null) {
                    out.remove(key)
                    repairs.add(DefRepair(problem.message, "Dropping '$key'; the rest of the definition stands."))
                } else {
                    out[key] = kept
                    repairs.add(DefRepair(problem.message, "Dropping that part of '$key'; the rest of it stands."))
                }
            }
        }
        // An unknown `g-` key, or one of ours with a value of the wrong shape (issue #822): the keyword goes, and the
        // rest of the definition stands. First, so the checks below read only well-shaped keywords.
        for ((key, value) in node) {
            // The merge directive stands at the top of an alteration of a global type, where the merge reads it.
            if (key == SCH.merge && altersGlobal && node === body) continue
            // An extension's directives stand at its top, where the resolution reads them (issue #990).
            if ((key == SCH.extends || key == SCH.merge) && extendsBase && node === body) continue
            val problem = SchGKeywords.problem(at, key, value) ?: continue
            out.remove(key)
            repairs.add(DefRepair(problem.message, "Dropping '$key'."))
        }

        when (val source = out[SCH.optionsSource]) {
            null -> {}
            !is String -> {
                out.remove(SCH.optionsSource)
                repairs.add(
                    DefRepair(
                        "$at declares '${SCH.optionsSource}' as $source, which is not an id.",
                        "Dropping '${SCH.optionsSource}'; the field takes free input.",
                    ),
                )
            }
            !in context.optionsProviders -> {
                out.remove(SCH.optionsSource)
                repairs.add(
                    DefRepair(
                        "$at sources its options from '$source', which no component registered.",
                        "Dropping '${SCH.optionsSource}'; the field takes free input.",
                    ),
                )
            }
            // Judged only for a stored definition, and only where its base does not name the same source at the same
            // place (see `base`). Dropped as an unregistered id is, in a sentence of the same shape: to a stored
            // definition, a source it may not name is as good as absent. The two are told apart, though -- the ids
            // are in source code, so saying which it is gives nothing away, and "no component registered" would send
            // someone hunting a typo.
            else -> if (source !in context.storedConfigMayName && baseNode?.get(SCH.optionsSource) != source && stored) {
                out.remove(SCH.optionsSource)
                repairs.add(
                    DefRepair(
                        "$at sources its options from '$source', which stored configuration may not name.",
                        "Dropping '${SCH.optionsSource}'; the field takes free input.",
                    ),
                )
            } else if (out[SCH.options] != null) {
                out.remove(SCH.optionsSource)
                repairs.add(
                    DefRepair(
                        "$at declares both '${SCH.options}' and '${SCH.optionsSource}'.",
                        "Dropping '${SCH.optionsSource}'; the declared options stand.",
                    ),
                )
            }
        }
        // Choices that follow another field (issue #2169) need choices: with its source dropped above, or none ever
        // declared -- here, or on the base's field this alters -- the keyword would refuse the whole definition at the parse.
        val offers = listOf(out, baseNode.orEmpty()).any { it[SCH.options] != null || it[SCH.optionsSource] != null }
        if (out[SCH.optionsBy] != null && !offers) {
            out.remove(SCH.optionsBy)
            repairs.add(DefRepair("$at has '${SCH.optionsBy}' and no choices.", "Dropping '${SCH.optionsBy}'."))
        }

        (out[SCH.visibleWhen] as? String)?.let { expression ->
            val detail = context.visibleWhenProblem(expression)
                ?: if (requiredHere) "gates a required property, which a caller it hides could never submit" else null
            if (detail != null) {
                out.remove(SCH.visibleWhen)
                repairs.add(
                    DefRepair(
                        "$at: '${SCH.visibleWhen}' expression '$expression' $detail.",
                        "Dropping '${SCH.visibleWhen}'; the field shows for every caller.",
                    ),
                )
            }
        }

        (out[SCH.errors] as? Map<*, *>)?.let { raw ->
            val jsonType = node[SCH.type] as? String
            // A number's bound may be exclusive instead (issue #823).
            val numeric = isNumericType(jsonType)
            val hasMin = node[minBoundKeyword(jsonType)] != null || numeric && node[SCH.exclusiveMinimum] != null
            val hasMax = node[maxBoundKeyword(jsonType)] != null || numeric && node[SCH.exclusiveMaximum] != null
            val kept = LinkedHashMap<String, Any?>()
            for ((k, v) in raw) {
                val codeKey = k.toString()
                val message = v as? String
                val known = codeKey == SCH.errorDefault || SchFailCode.entries.any { it.name == codeKey }
                val problems = when {
                    !known -> listOf("$at: '${SCH.errors}' names '$codeKey', which is not a failure code.")
                    message == null -> listOf("$at: the '${SCH.errors}' message for '$codeKey' is not text.")
                    else -> errorMessageTemplateProblems(
                        at, codeKey, message,
                        errorContextNames(SchFailCode.entries.firstOrNull { it.name == codeKey }, hasMin, hasMax),
                        MarkdownFragmentService.backendPassPrefix,
                    )
                }
                if (problems.isEmpty()) {
                    kept[codeKey] = v
                } else {
                    val degradedTo = "Dropping that message; the failure uses the validator's own wording."
                    problems.forEach { repairs.add(DefRepair(it, degradedTo)) }
                }
            }
            if (kept.size != raw.size) {
                if (kept.isEmpty()) out.remove(SCH.errors) else out[SCH.errors] = kept
            }
        }

        // Children. A property is judged against its parent's `required`, since a gate on a required one is refused;
        // `g-errors` and `g-layout` hold copy, and `g-merge` a merge directive -- not schema, so not walked into.
        val required = (node[SCH.required] as? List<*>).orEmpty().filterIsInstance<String>().toSet()
        for ((key, value) in out.entries.toList()) {
            out[key] = when {
                key == SCH.errors || key == SCH.layout || key == SCH.merge -> value
                key == SCH.properties && value is Map<*, *> ->
                    value.toJsonMap().mapValuesTo(LinkedHashMap()) { (child, childBody) ->
                        if (childBody is Map<*, *>) {
                            val baseChild = (baseNode?.get(SCH.properties) as? Map<*, *>)?.get(child) as? Map<*, *>
                            repairNode(
                                "$where property '$child'", childBody.toJsonMap(), child in required, isSchema,
                                baseChild?.toJsonMap(),
                            )
                        } else {
                            childBody
                        }
                    }
                // An item schema and a map's value schema are named as that: a fault in one is not the fault of the
                // array or the map that holds it (issue #1055), and saying it of them points the author at the wrong line.
                // Which keywords hold a schema, and how a fault inside one is placed, are the keyword table's to say
                // (issue #1056), so a keyword that learns to hold one is walked and worded here without being named here.
                isSchema && value is Map<*, *> && SchStdKeywords.isNode(key, value) -> repairNode(
                    "$at (${SchStdKeywords.nodePlace(key)})", value.toJsonMap(), requiredHere = false, isSchema = true,
                    baseMapAt(baseNode, key),
                )
                value is Map<*, *> ->
                    repairNode(at, value.toJsonMap(), requiredHere = false, isSchema = false, baseMapAt(baseNode, key))
                value is List<*> -> {
                    // Asked once for the list, not once an element.
                    val holdsSchemas = isSchema && SchStdKeywords.nodesIn(key, value).isNotEmpty()
                    // A list's elements line up with the base's by position -- a union's branches, say.
                    val baseList = baseNode?.get(key) as? List<*>
                    value.mapIndexed { i, it ->
                        if (it is Map<*, *>) {
                            val baseElement = (baseList?.getOrNull(i) as? Map<*, *>)?.toJsonMap()
                            repairNode(at, it.toJsonMap(), requiredHere = false, holdsSchemas, baseElement)
                        } else {
                            it
                        }
                    }
                }
                else -> value
            }
        }
        // A field whose choices follow another (issue #2169) must name another field of this object, which only the
        // object knows: one naming none would refuse the whole definition at the parse.
        (out[SCH.properties] as? Map<*, *>)?.let { props ->
            // An alteration or an extension states only what it changes: the rest is its base's.
            val inherited = if (node === body && (altersGlobal || extendsBase)) baseMapAt(baseNode, SCH.properties).orEmpty() else emptyMap()
            dropStrayOptionsBy(at, props.toJsonMap(), inherited, repairs)?.let { out[SCH.properties] = it }
        }
        return out
    }

    val repaired = repairNode(where, body, requiredHere = false, isSchema = true, base)
    return (if (repairs.isEmpty()) body else repaired) to repairs
}

/**
 * [props], an object's, with each `g-optionsBy` the parse would refuse dropped (issue #2169), on a field or its items: one
 * naming no other property of the object, a property that holds a list or an object, or a way back to itself. Each drop is
 * said in [repairs]; null when there is none. [inherited] are the properties an alteration or an extension of a type adds
 * to, which a field of its own may follow.
 */
private fun dropStrayOptionsBy(
    at: String, props: Map<String, Any?>, inherited: Map<String, Any?>, repairs: MutableList<DefRepair>,
): Map<String, Any?>? {
    val kept = LinkedHashMap(props)
    fun nodeOf(name: String): Map<*, *>? = (kept[name] ?: inherited[name]) as? Map<*, *>
    fun followed(name: String): String? =
        nodeOf(name)?.let { it[SCH.optionsBy] ?: (it[SCH.items] as? Map<*, *>)?.get(SCH.optionsBy) } as? String
    fun leadsBack(name: String): Boolean {
        val passed = mutableSetOf(name)
        var next = followed(name)
        while (next != null) {
            if (!passed.add(next)) return true
            next = followed(next)
        }
        return false
    }
    var changed = false
    for (name in props.keys) {
        val field = props[name] as? Map<*, *> ?: continue
        val by = followed(name) ?: continue
        val type = nodeOf(by)?.get(SCH.type)
        val fault = when {
            by == name || by !in props && by !in inherited -> "names no other property of the same object"
            type == SCT.array || type == SCT.kObject -> "names '$by', which holds no single value"
            leadsBack(name) -> "names '$by', which leads back to itself"
            else -> continue
        }
        val items = field[SCH.items] as? Map<*, *>
        kept[name] = when {
            field[SCH.optionsBy] != null -> field.toJsonMap() - SCH.optionsBy
            items != null -> field.toJsonMap() + (SCH.items to items.toJsonMap() - SCH.optionsBy)
            else -> continue
        }
        changed = true
        repairs.add(DefRepair("$at property '$name' has '${SCH.optionsBy}', which $fault.", "Dropping '${SCH.optionsBy}'; the field offers all its choices."))
    }
    return kept.takeIf { changed }
}

/** The map under [key] in [node], or null -- a step of [repairTypeDef]'s walk through its base. */
private fun baseMapAt(node: Map<String, Any?>?, key: String): Map<String, Any?>? = (node?.get(key) as? Map<*, *>)?.toJsonMap()

/**
 * Malformed **backend** `%{...}` blocks in a layout's copy (issue #605) -- the registry-free half of the
 * fragment-pull check. A layout field's copy (`label`, `description`, `readDescription`, `hint`, `entryLabel`) may
 * carry a `%{@t("…")}` pull resolved at delivery; an unterminated or empty `%{...}` block would otherwise fail per request, so it is caught here
 * at boot. Whether a well-formed pull actually *resolves* (its target file and key exist) is a cross-service
 * check that needs the fragment registry, which is not available to this startup-phase service: it runs in
 * the regular phase, in `LayoutCheckService` via `SchemaService.checkLayoutPulls` (issue #620). So a literal pull that
 * misses is now refused at boot; only a *computed* or guarded pull can miss at delivery, where it degrades
 * gracefully (`resolveDeliveredLayouts`).
 *
 * Theme: #TPLPS.
 */
fun layoutBackendBlockProblems(where: String, layout: SchLayout): List<Problem> {
    val problems = mutableListOf<Problem>()
    fun checkBackendBlocks(what: String, at: String, text: String?) {
        if (text == null || MarkdownFragmentService.backendPassPrefix !in text) {
            return
        }
        for (issue in text.analyzeTemplate(MarkdownFragmentService.backendPassPrefix).issues) {
            problems.add(
                layoutProblem(
                    LayoutError.malformedTemplate,
                    "$where: the '${SCH.layout}' $what has a malformed backend block: ${issue.message}",
                    at, issue,
                ),
            )
        }
    }
    checkBackendBlocks("heading", SL.label, layout.label)
    checkBackendBlocks("introduction", SL.description, layout.description)
    // The form-level strings (issue #641) are delivered through the same backend pass (issue #814).
    for ((key, text) in layout.strings) {
        checkBackendBlocks("string '$key'", "${SL.strings}.$key", text)
    }
    for ((i, field) in layout.fields.withIndex()) {
        val at = "${SL.schemaFields}[$i]"
        checkBackendBlocks("${field.field}'s label", "$at.${SL.label}", field.label)
        checkBackendBlocks("${field.field}'s description", "$at.${SL.description}", field.description)
        checkBackendBlocks("${field.field}'s hint", "$at.${SL.hint}", field.hint)
        checkBackendBlocks("${field.field}'s entry label", "$at.${SL.entryLabel}", field.entryLabel)
        checkBackendBlocks("${field.field}'s description when read", "$at.${SL.readDescription}", field.readDescription)
        // An error override (issue #588) is frontend `${'$'}{…}`-only; delivery does not run the backend pass
        // over it, so a `%{…}` block there would ship raw. Refuse any -- not merely a malformed one --
        // rather than let it render as literal text.
        for ((codeKey, message) in field.errors) {
            if (MarkdownFragmentService.backendPassPrefix in message &&
                message.analyzeTemplate(MarkdownFragmentService.backendPassPrefix).blockCount > 0
            ) {
                problems.add(
                    layoutProblem(
                        LayoutError.backendBlock,
                        "$where: the '${SCH.layout}' error '$codeKey' for '${field.field}' uses a backend block " +
                            "('%{…}'); a layout error message supports only frontend parameter substitution (see #588).",
                        "$at.${SL.errors}.$codeKey",
                    ),
                )
            }
        }
    }
    return problems
}

/**
 * Everything wrong with type [name]'s `g-layout` in [body] (issue #909): the block's own parse problems when it does
 * not parse, else what the boot checks find against [type] -- its fields, its copy templates, and its backend
 * blocks. Empty when [body] declares no layout. [where] names the type in the checks' messages. Shared by the
 * global boot check and the client-variant build, which each drop a layout this finds fault with.
 */
fun layoutProblems(name: String, where: String, body: Map<*, *>, type: SchType?): List<Problem> =
    when (val parsed = parseTypeLayout(name, body)) {
        is Parsed.Failed -> parsed.problems
        is Parsed.Ok -> parsed.value?.let { layout ->
            buildList {
                addAll(layoutFieldProblems(where, layout, type))
                addAll(layoutTemplateProblems(where, layout, type))
                addAll(layoutBackendBlockProblems(where, layout))
            }
        }.orEmpty()
    }
