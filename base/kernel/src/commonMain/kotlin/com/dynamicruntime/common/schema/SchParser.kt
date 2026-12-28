package com.dynamicruntime.common.schema

import com.dynamicruntime.common.annotation.KdrPrivate
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.filekind.FileKind
import com.dynamicruntime.common.filekind.FileKinds
import com.dynamicruntime.common.gedra.SchUniqueKey
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.lacksUniqueText
import com.dynamicruntime.common.gedra.uniqueKeyProblem
import com.dynamicruntime.common.table.CSVT
import com.dynamicruntime.common.table.DTAB
import com.dynamicruntime.common.user.UserFieldLabels
import com.dynamicruntime.common.util.Parsed
import com.dynamicruntime.common.util.Problem
import com.dynamicruntime.common.util.ProblemLocation
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.checkTemplateSyntax
import com.dynamicruntime.common.util.toJsonMap
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptDouble
import com.dynamicruntime.common.util.toOptStr

/**
 * Parses a `$defs`-style map of JSON Schema types (e.g., the output of
 * `schemaDefs { ... }`) into resolved [SchType] / [SchProperty] objects.
 *
 * Every `$ref` is checked: its target must be one of the types in [defs] or in
 * [existingTypes]; otherwise a [KdrException] is thrown. `oneOf` needs a declared discriminator (see
 * [parseVariants]) and `if`/`then`/`else` is read in one narrow shape (see [parseCondition]).
 *
 * **An unrecognized keyword is ignored, not rejected** — deliberately, so a document may carry keywords of its own
 * as documentation. Note what that costs, because it is not free: a keyword we do not read constrains nothing,
 * silently. Before issue #252 a `oneOf` parsed to a type with no `type`, no properties and `additionalProperties`
 * true, so a document could claim to be a discriminated union and enforce nothing at all, with no symptom. That is
 * the argument for reading a construct rather than deferring it, and the reason [SCH.discriminator] is *required*
 * alongside a `oneOf` we do read.
 *
 * It is also why the standard keywords that would imply large behavior we do not have are **refused** by name
 * ([refusedKeywords], issue #823) rather than ignored: `enum`, `allOf`, `anyOf`, `not` and `dependentSchemas`. A
 * denylist, not an allowlist: any other keyword stays allowed. Our own `g-` keywords are the opposite -- a closed
 * list, checked by [SchGKeywords].
 *
 * **A keyword we do read is held to its shape** ([SchStdKeywords], issue #1053): `type: "strng"`, `required:
 * "name"`, `properties: []` and `additionalProperties: "no"` are each refused by name, where each used to be read as
 * though the keyword were absent -- the same silence, reached by a typo in a value rather than in a key.
 *
 * @return the newly parsed types keyed by fully qualified name.
 */
fun parseSchemaTypes(
    defs: Map<String, Any?>,
    existingTypes: Map<String, SchType> = emptyMap(),
): Map<String, SchType> = parseSchemaTypesInto(SchParseState(), defs, existingTypes)

/**
 * The parse behind [parseSchemaTypes] and [analyzeSchemaTypes], recording in [state] where it is, so a fault it
 * throws can be located.
 */
@KdrPrivate
fun parseSchemaTypesInto(
    state: SchParseState,
    defs: Map<String, Any?>,
    existingTypes: Map<String, SchType>,
): Map<String, SchType> {
    val parsed = LinkedHashMap<String, SchType>()
    for ((name, raw) in defs) {
        if (raw is Map<*, *>) {
            state.enter(name)
            parsed[name] = parseNode(name, raw.toJsonMap(), state)
            state.exit()
        }
    }
    // Resolve $refs against the existing types plus the just-parsed ones.
    val registry = HashMap(existingTypes)
    registry.putAll(parsed)
    for (pending in state.pendingRefs) {
        val refName = pending.prop.refName ?: continue
        state.at(pending.path)
        pending.prop.valueType = registry[refName]
            ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$$refName'.")
    }
    // Bind array element types whose `items` was a $ref (deferred the same way as property refs, so a target
    // parsed later -- or a self-reference via items -- resolves without expanding during parsing).
    for (item in state.pendingItemRefs) {
        state.at(item.path)
        item.array.itemType = registry[item.refName]
            ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$${item.refName}'.")
    }
    // And a map's value type whose `additionalProperties` was a $ref, the same way (issue #1055).
    for (value in state.pendingMapValueRefs) {
        state.at(value.path)
        value.map.additionalValueType = registry[value.refName]
            ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$${value.refName}'.")
    }
    // And a table field's row type whose `g-fileRows` was a $ref, the same way (issue #1882).
    for (rows in state.pendingFileRowRefs) {
        state.at(rows.path)
        rows.field.fileRowType = registry[rows.refName]
            ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$${rows.refName}'.")
    }
    // Bind a union's branches for the same reason: a branch is normally a $ref, and one of them may refer
    // back to the union itself. Done a whole union at a time so the branches land in the order the document
    // declared them, mixed inline and $ref included -- "branch 3" in a boot-check message has to be the
    // reader's third branch, or the diagnostic sends them to the wrong place.
    for (union in state.pendingBranchRefs) {
        state.at(union.path)
        for (source in union.sources) {
            union.variants.branches.add(
                source.inline ?: registry[source.refName]
                    ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$${source.refName}'."),
            )
        }
        union.defaultRef?.let { ref ->
            union.variants.defaultBranch = registry[ref]
                ?: throw schemaFault(SchemaError.unknownRef, $$"Schema $ref to unknown type '$$ref'.")
        }
        indexVariants(union.owner, union.variants)
    }
    for (keyed in state.pendingKeyedTypes) {
        state.at(keyed.path)
        // Only a type with a primary key is judged as one: a type here for its key over several fields alone (issue #2128)
        // may have a unique field too.
        if (keyed.type.primaryKey.isNotEmpty()) {
            primaryKeyProblem(keyed.type, keyed.where)?.let { throw schemaFault(SchemaError.badPrimaryKey, it) }
        }
        uniqueKeyProblem(keyed.type, keyed.where)?.let { throw schemaFault(SchemaError.badValue, it) }
    }
    // A table's columns are judged once every `$ref` is bound (issue #1882): its row type, and a column's type, may be one.
    for (table in state.pendingTableTypes) {
        state.at(table.path)
        tableRowsProblem(table.type, table.where)?.let { throw schemaFault(SchemaError.badTable, it) }
    }
    // Choices that follow another field are judged once every `$ref` is bound (issue #2169): the field followed may be one.
    for (following in state.pendingFollowers) {
        state.at(following.path)
        followedProblem(following.type, following.where)?.let { throw schemaFault(SchemaError.badValue, it) }
    }
    return parsed
}

/**
 * What is wrong with [type]'s `g-primaryKey` (issue #1521), or null: each field it names must be one [type] declares,
 * required -- a key that can be omitted tells nothing apart -- a scalar, since keys are compared by value, and not
 * derived, since identity that depends on a computation would re-partition stored data whenever the computation
 * changed. [where] names the type, as the parse's other messages do.
 */
@KdrPrivate
fun primaryKeyProblem(type: SchType, where: String): String? {
    val key = SCH.primaryKey
    if (type.primaryKey.toSet().size != type.primaryKey.size) {
        return "$where lists a field twice in its '$key'."
    }
    type.properties.entries.firstOrNull { it.value.valueType.unique != null }?.let {
        return "$where has both '$key' and the field '${it.key}' with '${SCH.unique}'. A unique field is one of a trait with a " +
            "single entry on each form; a keyed one could hold its value twice on one form."
    }
    for (field in type.primaryKey) {
        val prop = type.properties[field]
            ?: return "$where names '$field' in its '$key', but declares no such field. A key has to be one of the type's own fields."
        if (field !in type.required) {
            return "$where names '$field' in its '$key', but that field is not required. A key that can be omitted cannot " +
                "tell two values apart, so it has to be required."
        }
        val fieldType = prop.valueType
        if (!isScalarType(fieldType.jsonType)) {
            return "$where names '$field' in its '$key', but that field is not a scalar. A key is compared by value, so it " +
                "has to be a string, number, integer, or boolean."
        }
        if (fieldType.derived) {
            return "$where names the derived field '$field' in its '$key'. Identity that depends on a computation " +
                "re-partitions stored data whenever the computation changes."
        }
    }
    return null
}

/** A property whose value is a `$ref`, awaiting binding in the resolution pass; [path] is where it was read. */
@KdrPrivate
class PendingRef(val prop: SchProperty, val path: String)

/** An array [SchType] whose `items` is a `$ref` ([refName]), awaiting binding in the resolution pass. */
@KdrPrivate
class PendingItemRef(val array: SchType, val refName: String, val path: String)

/** A map [SchType] whose `additionalProperties` is a `$ref` ([refName]), awaiting binding in the resolution pass. */
@KdrPrivate
class PendingMapValueRef(val map: SchType, val refName: String, val path: String)

/** A table field ([field]) whose `g-fileRows` is a `$ref` ([refName]), awaiting binding in the resolution pass. */
@KdrPrivate
class PendingFileRowRef(val field: SchType, val refName: String, val path: String)

/**
 * A [type] whose fields are judged once the resolution pass binds them -- one declaring a `g-primaryKey`, or a table
 * field, whose columns are -- and [where] names it.
 */
@KdrPrivate
class PendingTypeCheck(val type: SchType, val path: String, val where: String)

/** One declared branch: parsed in place ([inline]) or named for the resolution pass ([refName]). */
@KdrPrivate
class BranchSource(val inline: SchType?, val refName: String?)

/**
 * A union awaiting branch binding. Held per union rather than per branch, so declaration order survives
 * resolution, and carries [owner] only so the boot check can name the type in its message.
 */
@KdrPrivate
class PendingBranchRef(
    val variants: SchVariants,
    val sources: List<BranchSource>,
    val defaultRef: String?,
    var owner: SchType?,
    val path: String,
)

/**
 * Checks a resolved union and builds its value-to-branch index (issue #252).
 *
 * **Every branch must declare a `const` for the discriminator property.** That is stricter than OpenAPI, which
 * lets `mapping` carry the association instead, and the strictness is the point: it is what makes the document
 * validate identically without the keyword, so a stock validator — which ignores `discriminator` entirely and
 * tries each branch — reaches our verdict rather than a different one. A union whose branches do not say what
 * they are would need our reader to be correct, which is exactly the dependency the design avoids.
 *
 * The message names the branch, because "some branch is missing a const" in a fifty-type document is the kind
 * of diagnostic that costs an afternoon.
 */
@KdrPrivate
fun indexVariants(owner: SchType?, variants: SchVariants) {
    val where = owner?.name?.let { " of '$it'" } ?: ""
    val byValue = LinkedHashMap<String, SchType>(variants.branches.size)
    variants.branches.forEachIndexed { index, branch ->
        val prop = branch.properties[variants.discriminator]
            ?: throw schemaFault(
                SchemaError.badUnion,
                "Branch ${index + 1}$where declares no '${variants.discriminator}' property, so nothing " +
                    "selects it. Every branch of a discriminated union must declare the discriminator with a " +
                    "'${SCH.const}'.",
            )
        val declared = prop.valueType.constValue.toOptStr()
            ?: throw schemaFault(
                SchemaError.badUnion,
                "Branch ${index + 1}$where has no '${SCH.const}' for '${variants.discriminator}', so nothing " +
                    "selects it.",
            )
        val clash = byValue.put(declared, branch)
        if (clash != null) {
            throw schemaFault(
                SchemaError.badUnion,
                "Branch ${index + 1}$where repeats the '${variants.discriminator}' value '$declared'; each " +
                    "branch must claim its own.",
            )
        }
    }
    variants.byValue = byValue
}

/**
 * Parses `oneOf` + `discriminator` into a [SchVariants], or null when the node declares no `oneOf`.
 *
 * **A `oneOf` without a `discriminator` is rejected**, and that is a deliberate new strictness rather than an
 * oversight. It does not conflict with ignoring keywords we do not know: that policy exists, so an unheard-of
 * keyword cannot reject a standard-valid document, whereas this is a keyword we now read and a construct we
 * decline to guess at. Try-every-branch is the thing we chose not to build — when nothing matches, it has no
 * principled way to say whose failures to report — so accepting the document and quietly enforcing nothing
 * would recreate exactly the silence this issue exists to end.
 */
@KdrPrivate
fun parseVariants(name: String?, map: Map<String, Any?>, state: SchParseState, depth: Int): SchVariants? {
    val rawBranches = map[SCH.oneOf] as? List<*> ?: return null
    val where = name?.let { " on '$it'" } ?: ""
    val rawDiscriminator = map[SCH.discriminator]
    if (rawDiscriminator !is Map<*, *>) {
        throw schemaFault(
            SchemaError.badUnion,
            "'${SCH.oneOf}'$where has no '${SCH.discriminator}'. A union has to say which property selects " +
                "the branch, so a failure can be reported against the branch that was meant.",
        )
    }
    val discriminator = rawDiscriminator.toJsonMap()[SCH.propertyName].toOptStr()
        ?: throw schemaFault(SchemaError.badUnion, "'${SCH.discriminator}'$where has no '${SCH.propertyName}'.")
    if (rawBranches.isEmpty()) {
        throw schemaFault(SchemaError.badUnion, "'${SCH.oneOf}'$where declares no branches.")
    }
    val unionPath = state.path().orEmpty()
    val sources = rawBranches.mapIndexedNotNull { i, raw ->
        val branchMap = (raw as? Map<*, *>)?.toJsonMap() ?: return@mapIndexedNotNull null
        val ref = branchMap[SCH.dRef].toOptStr()
        if (ref != null) {
            refSiblingProblem("A '${SCH.oneOf}' branch$where", branchMap, refAnnotationKeys)?.let { throw it.toException() }
            BranchSource(null, refTargetName(ref))
        } else {
            state.enter("${SCH.oneOf}[$i]")
            BranchSource(parseNode(null, branchMap, state, depth + 1), null).also { state.exit() }
        }
    }
    val variants = SchVariants(discriminator, mutableListOf(), null)
    state.pendingBranchRefs.add(
        PendingBranchRef(
            variants,
            sources,
            rawDiscriminator.toJsonMap()[SCH.defaultMapping].toOptStr()?.let { refTargetName(it) },
            owner = null,
            path = unionPath,
        ),
    )
    return variants
}

/**
 * Parses `if` / `then` / `else` into a [SchCondition], or null when the node declares none (issue #253).
 *
 * **Only the shape the entity model needs is accepted**: an `if` testing one property against a `const`, and
 * `then` / `else` clauses that require or forbid properties. Anything else is refused with a message naming
 * what was not understood.
 *
 * That refusal is a deliberate behavior change, and worth being clear-eyed about: such a document parsed
 * before this and simply did nothing. General `if`/`then`/`else` applies an arbitrary subschema, which is a
 * far larger surface than the entity model has asked for, and honoring a fragment of it would produce a
 * schema that constrains *some* of what it appears to. A conditional that silently half-works is not
 * diagnosable from the outside — there is no failure to notice — which is the same argument that made a
 * discriminator-less `oneOf` an error in #252.
 *
 * It is not in tension with ignoring keywords we do not know: that policy protects a standard-valid document
 * from a keyword nobody here has heard of, whereas this is a keyword we now read and a construct we decline
 * to guess at.
 */
@KdrPrivate
fun parseCondition(name: String?, map: Map<String, Any?>): SchCondition? {
    val where = name?.let { " on '$it'" } ?: ""
    val rawIf = map[SCH.kIf]
    val rawThen = map[SCH.kThen]
    val rawElse = map[SCH.kElse]
    if (rawIf == null) {
        if (rawThen != null || rawElse != null) {
            throw schemaFault(
                SchemaError.badCondition,
                "'${SCH.kThen}'/'${SCH.kElse}'$where without an '${SCH.kIf}' decides nothing.",
            )
        }
        return null
    }
    if (rawThen == null && rawElse == null) {
        throw schemaFault(
            SchemaError.badCondition,
            "'${SCH.kIf}'$where has no '${SCH.kThen}' or '${SCH.kElse}', so it constrains nothing.",
        )
    }
    val ifMap = (rawIf as? Map<*, *>)?.toJsonMap()
        ?: throw schemaFault(SchemaError.badCondition, "'${SCH.kIf}'$where must be a schema object.")
    val tested = ifMap[SCH.properties].toJsonMapOrEmpty()
    if (tested.size != 1) {
        throw schemaFault(
            SchemaError.badCondition,
            "'${SCH.kIf}'$where must test exactly one property with a '${SCH.const}'; this layer reads that " +
                "shape only. Anything more general is not supported, and is refused rather than half-applied.",
        )
    }
    val (property, rawTest) = tested.entries.first()
    val test = (rawTest as? Map<*, *>)?.toJsonMap()
        ?: throw schemaFault(
            SchemaError.badCondition, "'${SCH.kIf}'$where must test '$property' with a '${SCH.const}'.",
        )
    if (SCH.const !in test) {
        throw schemaFault(
            SchemaError.badCondition,
            "'${SCH.kIf}'$where tests '$property' with something other than a '${SCH.const}'; only a " +
                "constant comparison is supported.",
        )
    }
    val (thenRequired, thenForbidden) = parseClause(SCH.kThen, rawThen, where)
    val (elseRequired, elseForbidden) = parseClause(SCH.kElse, rawElse, where)
    return SchCondition(property, test[SCH.const], thenRequired, thenForbidden, elseRequired, elseForbidden)
}

/**
 * One `then` or `else` clause: `required` names what must be present, `not: {required: […]}` what must be
 * absent. Those two are the whole supported vocabulary, so a clause carrying anything else is refused.
 */
private fun parseClause(keyword: String, raw: Any?, where: String): Pair<Set<String>, Set<String>> {
    if (raw == null) {
        return emptySet<String>() to emptySet()
    }
    val clause = (raw as? Map<*, *>)?.toJsonMap()
        ?: throw schemaFault(SchemaError.badCondition, "'$keyword'$where must be a schema object.")
    val required = parseRequired(clause[SCH.required])
    val forbidden = parseRequired(clause[SCH.not].toJsonMapOrEmpty()[SCH.required])
    val understood = setOf(SCH.required, SCH.not)
    val extra = clause.keys.filter { it !in understood }
    if (extra.isNotEmpty()) {
        throw schemaFault(
            SchemaError.badCondition,
            "'$keyword'$where carries ${extra.joinToString(", ") { "'$it'" }}; only '${SCH.required}' and " +
                "'${SCH.not}: {${SCH.required}: [...]}' are supported.",
        )
    }
    if (required.isEmpty() && forbidden.isEmpty()) {
        throw schemaFault(SchemaError.badCondition, "'$keyword'$where names no properties, so it constrains nothing.")
    }
    return required to forbidden
}

@KdrPrivate
fun parseNode(
    name: String?,
    map: Map<String, Any?>,
    state: SchParseState,
    depth: Int = 0,
    // What a refusal names: the type, or -- for a property's inline body -- the property.
    where: String = name?.let { "Type '$it'" } ?: "A schema",
): SchType {
    // Guard against runaway recursion -- e.g., a raw schema Map that references itself (see JsonUtil for the
    // same nesting guard on formatting). A legitimate schema never nests anywhere near this deep.
    if (depth > 20) {
        throw schemaFault(
            SchemaError.tooDeep, "Schema is nested too deeply (over 20 levels); it may contain a self-reference.",
        )
    }
    // Our own keywords are strict (issue #822): an unknown `g-` key, or one of ours with a value of the wrong shape,
    // fails the parse rather than being read leniently.
    SchGKeywords.problems(where, map).firstOrNull()?.let { throw it.toException() }
    refusedKeywordProblem(where, map)?.let { throw it.toException() }
    // And the standard keywords read below are held to their shapes (issue #1053), so the lenient reads that follow
    // -- `as? Boolean`, `is Map`, `is List` -- only ever meet a value of the right kind, or none.
    SchStdKeywords.problems(where, map).firstOrNull()?.let { throw it.toException() }
    val properties = LinkedHashMap<String, SchProperty>()
    val rawProps = map[SCH.properties]
    if (rawProps is Map<*, *>) {
        for ((k, v) in rawProps) {
            val pName = k.toOptStr() ?: continue
            if (v is Map<*, *>) {
                properties[pName] = parseProperty(pName, v.toJsonMap(), state, depth)
            }
        }
    }
    checkOptionsBy(where, properties)
    // The element schema of an array. A `$ref` here is deferred (bound in the resolution pass, like a property
    // ref), so a not-yet-parsed target -- or a self-reference via items -- resolves instead of expanding.
    val rawItems = map[SCH.items]
    var itemType: SchType? = null
    var itemRefName: String? = null
    if (rawItems is Map<*, *>) {
        val itemsMap = rawItems.toJsonMap()
        val itemRef = itemsMap[SCH.dRef].toOptStr()
        if (itemRef != null) {
            refSiblingProblem("The '${SCH.items}' of ${where.replaceFirstChar { it.lowercase() }}", itemsMap, refAnnotationKeys)
                ?.let { throw it.toException() }
            itemRefName = refTargetName(itemRef)
        } else {
            state.enter(SCH.items)
            // Named for where it is: a fault in an item schema is not the array's own (issue #1055).
            itemType = parseNode(null, itemsMap, state, depth + 1, where = "$where (${SchStdKeywords.nodePlace(SCH.items)})")
            state.exit()
        }
    }
    // The value schema of a map (issue #1055): `additionalProperties` given as a schema. Read as `items` is, a
    // `$ref` deferred to the resolution pass. True or false is the record's own switch, read below.
    val rawAdditional = map[SCH.additionalProperties]
    var additionalValueType: SchType? = null
    var additionalRefName: String? = null
    if (rawAdditional is Map<*, *>) {
        val additionalMap = rawAdditional.toJsonMap()
        val additionalRef = additionalMap[SCH.dRef].toOptStr()
        if (additionalRef != null) {
            additionalRefName = refTargetName(additionalRef)
        } else {
            state.enter(SCH.additionalProperties)
            additionalValueType = parseNode(null, additionalMap, state, depth + 1, where = "$where (${SchStdKeywords.nodePlace(SCH.additionalProperties)})")
            state.exit()
        }
    }
    val jsonType = map[SCH.type].toOptStr()
    val format = map[SCH.format].toOptStr()
    val variants = parseVariants(name, map, state, depth)
    val (fileKinds, fileMaxSize) = parseDataFile(where, map, jsonType, format)
    val tableRows = parseDataTable(where, map, fileKinds, state, depth)
    val userLabels = parseUserField(where, map, jsonType, format)
    val writers = parseWriters(where, map, jsonType, itemType, itemRefName)
    val (minBound, minExclusive) = parseBound(where, map, jsonType, lower = true)
    val (maxBound, maxExclusive) = parseBound(where, map, jsonType, lower = false)
    val schType = SchType(
        name = name,
        jsonType = jsonType,
        // Numeric types and recognized date formats are coercible by default; everything else is strict.
        allowCoerce = (map[SCH.allowCoerce] as? Boolean) ?: coercesByDefault(jsonType, format),
        // Scalars read an empty value as "not supplied"; arrays/objects opt in, and an untyped field -- which
        // constrains nothing -- is left alone.
        emptyIsAbsent = (map[SCH.emptyIsAbsent] as? Boolean) ?: isScalarType(jsonType),
        visibleOnly = parseVisibleOnly(map[SCH.visibleOnly], name, jsonType, format),
        outerWhitespace = parseOuterWhitespace(map[SCH.outerWhitespace], name, jsonType, format),
        longText = parseLongText(map[SCH.longText], name, jsonType, format, hasOptions = map[SCH.options] != null),
        fileKinds = fileKinds,
        fileMaxSize = fileMaxSize,
        userLabels = userLabels,
        writers = writers,
        fileRowType = tableRows.inline,
        fileMaxRows = tableRows.maxRows,
        computed = parseComputed(where, map, jsonType, format),
        pattern = parsePattern(where, map[SCH.pattern], jsonType, format),
        format = format,
        title = map[SCH.title].toOptStr(),
        description = map[SCH.description].toOptStr(),
        properties = properties,
        required = parseRequired(map[SCH.required]),
        // Default false when the type declares properties, true when it declares none (generic map). A schema
        // there makes the object a map of such values: undeclared properties are what it is for.
        additionalProperties = (rawAdditional as? Boolean) ?: (rawAdditional is Map<*, *> || properties.isEmpty()),
        itemType = itemType,
        options = parseOptions(where, map[SCH.options], jsonType, format),
        openOptions = map[SCH.openOptions] == true,
        optionsSource = map[SCH.optionsSource].toOptStr(),
        optionsBy = parseOptionsBy(where, map),
        constValue = parseConst(where, map[SCH.const], jsonType, format),
        // `true` or an object; either says the value is produced elsewhere, and only that much is read today.
        // An object's content is deliberately not kept: there is nothing to consume it, and a ride-along raw
        // map would be a field nobody reads that still has to be maintained.
        derived = map[SCH.derived].let { it == true || it is Map<*, *> },
        counter = parseCounter(where, map, jsonType, format),
        unique = parseUnique(where, map, jsonType, format, state.path()),
        uniqueTogether = parseUniqueTogether(where, map, state.path()),
        schemaDocument = map[SCH.schemaDocument] == true,
        variants = variants,
        condition = parseCondition(name, map),
        default = map[SCH.default],
        errorMessages = parseErrorMessages(map[SCH.errors], name),
        minBound = minBound,
        maxBound = maxBound,
        minExclusive = minExclusive,
        maxExclusive = maxExclusive,
        uniqueItems = parseUniqueItems(where, map[SCH.uniqueItems]),
        // Ordered, so a composite key keeps the order it was declared in (issue #487).
        primaryKey = (map[SCH.primaryKey] as? List<*>)?.mapNotNull { it.toOptStr() } ?: emptyList(),
        // Usages only (issue #1501): the registered kinds they name are resolved, and judged, in `base:common`.
        onWrite = parseFunctionUsages(map[SCH.onWrite]),
        // A display hint only (issue #540): carried through unread by validation, for a read-only renderer.
        presentation = map[SCH.presentation].toOptStr(),
        additionalValueType = additionalValueType,
    )
    if (additionalRefName != null) {
        state.pendingMapValueRefs.add(
            PendingMapValueRef(schType, additionalRefName, childPath(state.path().orEmpty(), SCH.additionalProperties)),
        )
    }
    if (itemRefName != null) {
        state.pendingItemRefs.add(PendingItemRef(schType, itemRefName, childPath(state.path().orEmpty(), SCH.items)))
    }
    if (tableRows.refName != null) {
        state.pendingFileRowRefs.add(PendingFileRowRef(schType, tableRows.refName, childPath(state.path().orEmpty(), SCH.fileRows)))
    }
    if (properties.values.any { it.refName == null && followedBy(it.valueType) != null }) {
        state.pendingFollowers.add(PendingTypeCheck(schType, state.path().orEmpty(), where))
    }
    if (schType.isDataTable()) state.pendingTableTypes.add(PendingTypeCheck(schType, state.path().orEmpty(), where))
    // Its key's fields are judged once their `$ref`s are bound (issue #1521): a field's type may be a reference. A key
    // over several fields (issue #2128) likewise.
    if (schType.primaryKey.isNotEmpty() || schType.uniqueTogether != null) {
        state.pendingKeyedTypes.add(PendingTypeCheck(schType, state.path().orEmpty(), where))
    }
    // The union was parsed before the type that owns it existed; give the boot check the name to complain
    // about now that it does.
    if (variants != null) {
        state.pendingBranchRefs.lastOrNull { it.variants === variants }?.owner = schType
    }
    return schType
}

/**
 * Which of JSON Schema's four lower-bound keywords applies to [jsonType] — `minimum` for a number,
 * `minLength` for a string, `minItems` for an array, `minProperties` for an object — or null when the type
 * measures nothing (a boolean, or an unconstrained field).
 *
 * A keyword belonging to a *different* type is simply not read, which is what JSON Schema itself does: a
 * validation keyword that does not apply to the instance type is ignored, not an error. Deliberately unlike
 * the check on `g-errors` keys, which is ours to define and so can afford to be strict — being strict here
 * would mean rejecting documents a standard validator accepts.
 */
@KdrPrivate
fun minBoundKeyword(jsonType: String?): String = when {
    isNumericType(jsonType) -> SCH.minimum
    jsonType == SCT.string -> SCH.minLength
    jsonType == SCT.array -> SCH.minItems
    jsonType == SCT.kObject -> SCH.minProperties
    else -> ""
}

/** The upper-bound counterpart of [minBoundKeyword]. */
@KdrPrivate
fun maxBoundKeyword(jsonType: String?): String = when {
    isNumericType(jsonType) -> SCH.maximum
    jsonType == SCT.string -> SCH.maxLength
    jsonType == SCT.array -> SCH.maxItems
    jsonType == SCT.kObject -> SCH.maxProperties
    else -> ""
}

/**
 * The lower ([lower]) or upper bound [map] declares for [jsonType], and whether it is exclusive -- (null, false)
 * when it declares none. The inclusive keyword is [minBoundKeyword] / [maxBoundKeyword]'s; a numeric type may also
 * declare `exclusiveMinimum` / `exclusiveMaximum` (issue #823), and where it declares both kinds on one side the
 * stricter wins, so one bound and one flag say exactly what is accepted. On any other type the exclusive keywords
 * are not read, as JSON Schema does not apply them there.
 *
 * An exclusive bound must be a number, as JSON Schema 2020-12 has it: draft 4's boolean form (`exclusiveMinimum:
 * true` beside `minimum`) is refused by name rather than read as no bound at all.
 */
@KdrPrivate
fun parseBound(where: String, map: Map<String, Any?>, jsonType: String?, lower: Boolean): Pair<Double?, Boolean> {
    val inclusive = map[if (lower) minBoundKeyword(jsonType) else maxBoundKeyword(jsonType)].toOptDouble()
    if (!isNumericType(jsonType)) return inclusive to false
    val keyword = if (lower) SCH.exclusiveMinimum else SCH.exclusiveMaximum
    val raw = map[keyword] ?: return inclusive to false
    val exclusive = (raw as? Number)?.toDouble()
        ?: throw schemaFault(
            SchemaError.badValue,
            "$where sets '$keyword' to ${if (raw is String) "'$raw'" else raw}; it must be a number (the bound " +
                "itself, as JSON Schema 2020-12 has it, not draft 4's true/false beside '${
                    if (lower) SCH.minimum else SCH.maximum
                }').",
        )
    val exclusiveWins = inclusive == null || (if (lower) exclusive >= inclusive else exclusive <= inclusive)
    return if (exclusiveWins) exclusive to true else inclusive to false
}

/**
 * Reads JSON Schema `pattern` (issue #823) into a [SchPattern], or null when absent. Only a plain string may carry
 * it -- the parser refuses it elsewhere, as it does `g-visibleOnly`: on a date or binary format the value is parsed
 * or is not text, so the pattern would check nothing where a standard validator checks the string; and on a
 * non-string it would constrain nothing, which is a mistake worth naming.
 */
@KdrPrivate
fun parsePattern(where: String, raw: Any?, jsonType: String?, format: String?): SchPattern? {
    if (raw == null) return null
    val source = raw as? String
        ?: throw schemaFault(SchemaError.badValue, "$where sets '${SCH.pattern}' to something other than text.")
    if (jsonType != SCT.string || isNonTextFormat(format)) {
        val actual = if (jsonType == SCT.string) "a '$format' string" else "'${jsonType ?: "untyped"}'"
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.pattern}', which applies to a plain string, and this type is $actual. It would " +
                "constrain nothing there.",
        )
    }
    return SchPattern.compileResult(where, source).orThrow()
}

/**
 * Reads the custom `g-computed` keyword (issue #1952): absent is null; otherwise text that parses as one script
 * expression, pulling no fragment copy (`@t`, which has no copy to pull from over a row's cells), on a scalar a cell can
 * carry -- a string (plain, or a day), a number, an integer, or a boolean -- and not beside a keyword that says the value
 * comes from somewhere else. What it names is the table's to judge ([tableRowsProblem]), since a column's neighbors are
 * not in sight here.
 */
fun parseComputed(where: String, map: Map<String, Any?>, jsonType: String?, format: String?): String? {
    val raw = map[SCH.computed] ?: return null
    val text = raw as? String
        ?: throw schemaFault(SchemaError.badValue, "$where sets '${SCH.computed}' to something other than text.")
    val expression = try {
        ScriptExpression.parse(text)
    } catch (e: KdrException) {
        throw schemaFault(SchemaError.badValue, "$where sets '${SCH.computed}' to '$text', which is not an expression: ${e.message}")
    }
    if (expression.pullsFragments) {
        throw schemaFault(
            SchemaError.badValue,
            "$where sets '${SCH.computed}' to '$text', which pulls copy with '@t'; a computed cell reads only its row.",
        )
    }
    val cellFormat = format == null || format == SFMT.date
    if (!isScalarType(jsonType) || !cellFormat) {
        val actual = if (format != null) "a '$format' ${jsonType ?: "value"}" else "'${jsonType ?: "untyped"}'"
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.computed}', which works out a cell -- a string, a day, a number, or a yes or no -- and " +
                "this type is $actual.",
        )
    }
    val clash = listOf(SCH.derived, SCH.counter, SCH.unique, SCH.const).firstOrNull { map[it] != null && map[it] != false }
    if (clash != null) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has both '${SCH.computed}' and '$clash'. A computed column's value is its expression's, so it can " +
                "neither come from elsewhere nor be fixed.",
        )
    }
    return text
}

/**
 * Reads the custom `g-counter` keyword (issue #1849): absent is null, and otherwise the id of the counter that fills the
 * field. Refused where a counter's value could not go -- anything but a plain string -- and beside what would say the
 * value comes from elsewhere ([SCH.derived]) or must be one of a list ([SCH.options], [SCH.const]). Whether the client
 * defines the counter is judged where its counters are known, not here.
 */
@KdrPrivate
fun parseCounter(where: String, map: Map<String, Any?>, jsonType: String?, format: String?): String? {
    val raw = map[SCH.counter] ?: return null
    val id = raw as? String
        ?: throw schemaFault(SchemaError.badValue, "$where sets '${SCH.counter}' to something other than text.")
    if (!CTR.idRegex.matches(id)) {
        throw schemaFault(
            SchemaError.badValue,
            "$where sets '${SCH.counter}' to '$id', which is not a counter id: ${CTR.idRule}.",
        )
    }
    if (jsonType != SCT.string || isNonTextFormat(format)) {
        val actual = if (jsonType == SCT.string) "a '$format' string" else "'${jsonType ?: "untyped"}'"
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.counter}', which numbers a plain string, and this type is $actual.",
        )
    }
    val clash = listOf(SCH.derived, SCH.options, SCH.const).firstOrNull { map[it] != null && map[it] != false }
    if (clash != null) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has both '${SCH.counter}' and '$clash'. A counter's field holds the id it was issued, so it can " +
                "neither be produced elsewhere nor be one of a list.",
        )
    }
    return id
}

/**
 * Reads the custom `g-unique` keyword (issue #1851): absent is null, and otherwise one of [UNQ.scopes]. Refused where two
 * values could not be compared as text -- anything but a plain string -- and beside what leaves a person nothing to
 * choose ([SCH.derived], [SCH.counter], [SCH.const]) or would put a secret in a message about it ([SCH.sensitive]).
 */
@KdrPrivate
fun parseUnique(where: String, map: Map<String, Any?>, jsonType: String?, format: String?, path: String?): String? {
    val raw = map[SCH.unique] ?: return null
    val scope = (raw as? String)?.takeIf { it in UNQ.scopes }
        ?: throw schemaFault(
            SchemaError.badValue, "$where sets '${SCH.unique}' to '$raw'; it must be one of ${UNQ.scopes.joinToString { "'$it'" }}.",
        )
    if (jsonType != SCT.string || isNonTextFormat(format)) {
        val actual = if (jsonType == SCT.string) "a '$format' string" else "'${jsonType ?: "untyped"}'"
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.unique}', which compares plain strings, and this type is $actual.",
        )
    }
    val clash = listOf(SCH.derived, SCH.counter, SCH.const, SCH.sensitive).firstOrNull { map[it] != null && map[it] != false }
    if (clash != null) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has both '${SCH.unique}' and '$clash'. A unique value is one a person chooses, which is named to them " +
                "when it is taken.",
        )
    }
    // A choice or a default a write would always refuse, since it has nothing to be compared by.
    val given = (map[SCH.options] as? List<*>).orEmpty().map { (it as? Map<*, *>)?.get(SCH.value) ?: it } + map[SCH.default]
    given.firstOrNull { it is String && lacksUniqueText(it) }?.let {
        throw schemaFault(
            SchemaError.badValue,
            "$where has '${SCH.unique}' and the choice or default '$it', which has no letter or digit to compare it by.",
        )
    }
    // Where it is: a field of the type's own, whose path has one `properties` in it and is no element of a list.
    val at = path.orEmpty()
    val nested = listOf(SCH.properties, SCH.items, SCH.additionalProperties)
    val inside = at.substringBeforeLast(".${SCH.properties}.", "").let { before -> nested.any { ".$it." in "$before." } }
    if (inside || nested.any { at.endsWith(".$it") }) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.unique}' inside a nested object or a list, where it is not checked. A unique field is one of a " +
                "trait's own data.",
        )
    }
    return scope
}

/**
 * Reads the custom `g-uniqueTogether` keyword (issue #2128): absent is null; otherwise an object of `fields`, a list of
 * names, and `scope`, [UNQ.owner] unless given. What its fields must be is judged once they are bound
 * ([uniqueKeyProblem]). Refused on a type nested in a trait's data, where no claim is made, as `g-unique` is.
 */
@KdrPrivate
fun parseUniqueTogether(where: String, map: Map<String, Any?>, path: String?): SchUniqueKey? {
    val raw = map[SCH.uniqueTogether] ?: return null
    val obj = raw as? Map<*, *> ?: throw schemaFault(
        SchemaError.badValue, "$where sets '${SCH.uniqueTogether}' to '$raw'; it must be an object of '${UNQ.fields}' and '${UNQ.scope}'.",
    )
    val fields = (obj[UNQ.fields] as? List<*>)?.map { it as? String ?: "" }?.takeIf { list -> list.isNotEmpty() && list.none { it.isBlank() } }
        ?: throw schemaFault(SchemaError.badValue, "$where's '${SCH.uniqueTogether}' needs '${UNQ.fields}', a list of the type's field names.")
    val scope = obj[UNQ.scope].toOptStr() ?: UNQ.owner
    // Nested when a step of its path is one into an object's fields or a list's items: whole steps, so a namespace or a
    // type whose name only begins with one of these words (`client.itemsCatalog`) is not taken for one.
    val nestedSteps = setOf(SCH.properties, SCH.items, SCH.additionalProperties)
    if (path.orEmpty().split('.').any { it in nestedSteps }) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.uniqueTogether}' inside a nested object or a list, where it is not checked. A key is one of a " +
                "trait's own data.",
        )
    }
    return SchUniqueKey(fields, scope)
}

/** Reads JSON Schema `uniqueItems` (issue #823): absent is false, and anything but true or false is refused. */
@KdrPrivate
fun parseUniqueItems(where: String, raw: Any?): Boolean {
    return (raw != null && raw as? Boolean
            ?: throw schemaFault(
        SchemaError.badValue, "$where sets '${SCH.uniqueItems}' to $raw; it must be true or false.",
    ))
}

/**
 * The standard keywords refused at parse time (issue #823), each with what to use instead. Each would imply
 * behavior we do not have -- general composition, negation, schema-valued dependencies -- or duplicates a
 * construct of ours, and ignoring one would leave a schema that looks as if it constrains and does not.
 *
 * A **denylist**, deliberately: any other keyword this layer does not read stays allowed, so a document may carry
 * keywords of its own. (`not` stays legal inside an `if`/`then`/`else` clause, where [parseCondition] reads it.)
 */
@KdrPrivate
val refusedKeywords: Map<String, String> = linkedMapOf(
    SCH.enum to "Declare the choices with '${SCH.options}' (the builder's option(...)); they export as 'enum'.",
    SCH.allOf to "Compose by extending a type, or declare the properties on the type itself.",
    SCH.anyOf to "Use a discriminated '${SCH.oneOf}', whose branches say which one they are.",
    SCH.not to "Constrain what is accepted directly; a negated schema is not supported. Inside a '${SCH.kThen}' or " +
        "'${SCH.kElse}' clause, '${SCH.not}': {'${SCH.required}': [...]} forbids properties.",
    SCH.dependentSchemas to "Use '${SCH.kIf}'/'${SCH.kThen}'/'${SCH.kElse}' to require or forbid properties by " +
        "another's value.",
)

/**
 * The first keyword of [map] in [refusedKeywords], as a [SchemaError.refusedKeyword] problem naming it and
 * [where]; null when there is none.
 */
@KdrPrivate
fun refusedKeywordProblem(where: String, map: Map<String, Any?>): Problem? =
    refusedKeywords.keys.firstOrNull { it in map }?.let { refusedKeywordProblem(where, it) }

/** [keyword] at [where] as a [SchemaError.refusedKeyword] problem, when it is one of [refusedKeywords]; else null. */
@KdrPrivate
fun refusedKeywordProblem(where: String, keyword: String): Problem? {
    val advice = refusedKeywords[keyword] ?: return null
    return Problem(SchemaError.refusedKeyword, "$where uses '$keyword', which is not supported. $advice")
}

/**
 * Reads the custom `g-visibleOnly` keyword (issue #543): absent is off, `true`/`false` say so, and anything
 * else fails the parse.
 *
 * **Strict where the standard keywords are lenient**, on the same reasoning as `g-errors`: this keyword is
 * ours to define, so a document a stock validator accepts is not at stake, and the failure it prevents is the
 * silent kind. A `"yes"` read as off would leave a field believing it was protected; so would `true` on an
 * integer, where the check never runs because no integer is a string. Both are refused by name at boot rather
 * than left to constrain nothing. A date-format or binary-format string is refused with the non-strings: its
 * value is parsed as a date, or is not text at all, so there are no characters for the rule to see.
 */
@KdrPrivate
fun parseVisibleOnly(raw: Any?, typeName: String?, jsonType: String?, format: String?): Boolean =
    parsePlainStringFlag(SCH.visibleOnly, raw, typeName, jsonType, format, hasOptions = false, "It would constrain nothing there.")

/**
 * Reads the custom `g-longText` keyword (issue #1550): absent is off, `true`/`false` say so, and anything else fails
 * the parse. Refused, as `g-visibleOnly` is, where there is no free text to be long: on another type, a date or binary
 * format, or a field with choices, which a form draws as a choice whatever this says.
 */
@KdrPrivate
fun parseLongText(raw: Any?, typeName: String?, jsonType: String?, format: String?, hasOptions: Boolean): Boolean =
    parsePlainStringFlag(SCH.longText, raw, typeName, jsonType, format, hasOptions, "There is no free text there.")

/**
 * A flag [keyword] that only a plain string may set (`g-visibleOnly`, `g-longText`): absent is off, `true`/`false` say
 * so, anything else fails the parse, and `true` is refused on another type, a date or binary format, or -- where
 * [hasOptions] says the field offers choices -- a choice, each naming the type and saying [why] in its own words.
 */
private fun parsePlainStringFlag(
    keyword: String, raw: Any?, typeName: String?, jsonType: String?, format: String?, hasOptions: Boolean, why: String,
): Boolean {
    if (raw == null) return false
    val where = typeName?.let { " on '$it'" } ?: ""
    val on = raw as? Boolean ?: throw schemaFault(SchemaError.badValue, "'$keyword'$where must be true or false, not '$raw'.")
    if (on && (jsonType != SCT.string || isNonTextFormat(format) || hasOptions)) {
        val actual = when {
            jsonType != SCT.string -> "'${jsonType ?: "untyped"}'"
            hasOptions -> "a string with choices"
            else -> "a '$format' string"
        }
        throw schemaFault(SchemaError.notApplicable, "'$keyword'$where applies to a plain string, and this type is $actual. $why")
    }
    return on
}

/**
 * Reads the custom `g-outerWhitespace` keyword (issues #541, #765): absent is null, `"trim"` / `"reject"` /
 * `"keep"` map to [SchOuterWhitespace], and anything else fails the parse. Null is not the same as `"keep"`:
 * the validator trims a null-mode plain string on the input path by default (#765), and `"keep"` is the opt-out.
 *
 * **Strict where the standard keywords are lenient**, on the same reasoning as [parseVisibleOnly]: the keyword
 * is ours, so no stock-validator document is at stake, and the failure it prevents is the silent kind -- a
 * `"strip"` misspelling read as "leave whitespace alone" would quietly disable the protection, and `"trim"` on
 * an integer would constrain nothing (no integer is a string, so the check never runs). Both are refused by
 * name at boot. A date-format or binary-format string is refused with the non-strings: its value is parsed as
 * a date, or is not text at all, so there is no edge whitespace for the rule to see.
 */
@KdrPrivate
fun parseOuterWhitespace(raw: Any?, typeName: String?, jsonType: String?, format: String?): SchOuterWhitespace? {
    if (raw == null) return null
    val where = typeName?.let { " on '$it'" } ?: ""
    val mode = when (raw) {
        SOWS.trim -> SchOuterWhitespace.trim
        SOWS.reject -> SchOuterWhitespace.reject
        SOWS.keep -> SchOuterWhitespace.keep
        else -> throw schemaFault(
            SchemaError.badValue,
            "'${SCH.outerWhitespace}'$where must be '${SOWS.trim}', '${SOWS.reject}' or '${SOWS.keep}', not '$raw'."
        )
    }
    if (jsonType != SCT.string || isNonTextFormat(format)) {
        val actual = if (jsonType == SCT.string) "a '$format' string" else "'${jsonType ?: "untyped"}'"
        throw schemaFault(
            SchemaError.notApplicable,
            "'${SCH.outerWhitespace}'$where applies to a plain string, and this type is $actual. It would " +
                "constrain nothing there."
        )
    }
    return mode
}

/** Whether a JSON Schema type is one of the numeric types (part of the [SCH.allowCoerce] default). */
@KdrPrivate
fun isNumericType(jsonType: String?): Boolean = jsonType == SCT.integer || jsonType == SCT.number

/**
 * Whether a JSON Schema type is a single value rather than a container (the [SCH.emptyIsAbsent] default).
 * An unconstrained (null) type is deliberately not scalar: there is no basis for reading its emptiness.
 */
@KdrPrivate
fun isScalarType(jsonType: String?): Boolean =
    jsonType == SCT.string || jsonType == SCT.boolean || isNumericType(jsonType)

/**
 * Whether a type coerces from a string unless the schema says otherwise -- the [SCH.allowCoerce] default
 * (issue #439).
 *
 * **The rule is "could this only ever arrive as text?"** A query string and a form encoding carry nothing but
 * strings, so a parameter of one of these types could not be supplied *at all* without coercion: there would
 * be no spelling of `5` or of `true` that worked. Strings, arrays, and objects are left strict because they
 * have a faithful spelling on those transports already, or no sensible one at all.
 *
 * Booleans were the odd omission, and the asymmetry was invisible until it bit: `?publicApi=true` failed as a
 * `wrongType` while `?limit=5` beside it worked, with nothing at either declaration to say why. Note that
 * admitting them costs less strictness than it sounds -- see `parseExactBool`, which recognizes a closed set
 * of spellings rather than guessing.
 */
@KdrPrivate
fun coercesByDefault(jsonType: String?, format: String?): Boolean =
    isNumericType(jsonType) || jsonType == SCT.boolean || isDateFormat(format)

/** Whether a `format` value is one of the date formats we validate/coerce ([SFMT.date] / [SFMT.dateTime]). */
@KdrPrivate
fun isDateFormat(format: String?): Boolean = format == SFMT.date || format == SFMT.dateTime

/**
 * Whether [format] marks file content ([SFMT.binary]) — OpenAPI's `type: string, format: binary`.
 *
 * The one question everything else asks: the validator asks it to leave the value alone (it is a `ContentData`,
 * not text), the dispatcher asks it to decide a request is a multipart upload, and the frontend asks it to
 * render a file picker instead of a text box.
 */
fun isBinaryFormat(format: String?): Boolean = format == SFMT.binary

/** Whether [format] marks a file in a form's data ([SFMT.dataFile]): a string naming a data file record (issue #1834). */
fun isDataFileFormat(format: String?): Boolean = format == SFMT.dataFile

/** Whether [format] marks a user of the form's client ([SFMT.user]): a string holding the user's id (issue #1937). */
fun isUserFormat(format: String?): Boolean = format == SFMT.user

/**
 * Whether [format] makes a string something other than free text: a date, which is parsed; file content, which is not
 * text at all; or a data file's or a user's id, which names a record (issues #1834, #1937). The keywords that shape free
 * text -- a pattern, choices, a `const`, edge whitespace, `g-visibleOnly`, `g-longText` -- are refused on such a string.
 */
fun isNonTextFormat(format: String?): Boolean =
    isDateFormat(format) || isBinaryFormat(format) || isDataFileFormat(format) || isUserFormat(format)

/** A table field's rows as [parseDataTable] reads them: an [inline] row type, or a [refName] to bind; its [maxRows]. */
@KdrPrivate
class TableRowsParse(val inline: SchType?, val refName: String?, val maxRows: Int?)

/**
 * Reads a table field's `g-fileRows` and `g-fileMaxRows` (issue #1882), or nothing when the field declares neither.
 * Refuses, naming [where]: `g-fileRows` on a field whose [kinds] are not exactly `csv` -- off a file field it was
 * already refused by [parseDataFile] -- and `g-fileMaxRows` without it, or that is not a whole number from 1 to
 * [CSVT.maxRows]. The row type is parsed like an array's `items`: inline in place, or a `$ref` left to the
 * resolution pass. What its columns may be is judged after that pass ([tableRowsProblem]).
 *
 * Theme: #DTABL.
 */
@KdrPrivate
fun parseDataTable(where: String, map: Map<String, Any?>, kinds: List<FileKind>, state: SchParseState, depth: Int): TableRowsParse {
    val rawRows = map[SCH.fileRows]
    val rawMax = map[SCH.fileMaxRows]
    if (rawRows == null) {
        if (rawMax != null) {
            throw schemaFault(
                SchemaError.notApplicable,
                "$where has '${SCH.fileMaxRows}', which applies to a field holding a CSV table, one with '${SCH.fileRows}'.",
            )
        }
        return TableRowsParse(null, null, null)
    }
    if (kinds.map { it.id } != listOf(FKIND.csv)) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.fileRows}', the rows of a CSV table, so it must hold only '${FKIND.csv}' in '${SCH.fileKinds}'.",
        )
    }
    val maxRows = rawMax?.let { raw ->
        val n = (raw as? Number)?.toDouble() ?: raw.toOptStr()?.toDoubleOrNull()
        if (n == null || n < 1 || n > CSVT.maxRows || n != kotlin.math.floor(n)) {
            throw schemaFault(
                SchemaError.badValue,
                "$where sets '${SCH.fileMaxRows}' to ${describeSchemaValue(raw)}; it must be a whole number of rows from 1 " +
                    "to ${CSVT.maxRows}.",
            )
        }
        n.toInt()
    }
    // The keyword's shape is an object, checked before this ([SchGKeywords]).
    val rowsMap = (rawRows as Map<*, *>).toJsonMap()
    val ref = rowsMap[SCH.dRef].toOptStr()
    if (ref != null) {
        refSiblingProblem("The '${SCH.fileRows}' of ${where.replaceFirstChar { it.lowercase() }}", rowsMap, refAnnotationKeys)
            ?.let { throw it.toException() }
        return TableRowsParse(null, refTargetName(ref), maxRows)
    }
    state.enter(SCH.fileRows)
    val inline = parseNode(null, rowsMap, state, depth + 1, where = "$where (${SchStdKeywords.nodePlace(SCH.fileRows)})")
    state.exit()
    return TableRowsParse(inline, null, maxRows)
}

/**
 * What is wrong with table field [field]'s row type (issue #1882), or null: it must be an object that declares its
 * columns -- 1 to [CSVT.maxColumns] properties, no union, no undeclared ones -- and each column a value a CSV cell
 * holds as text: a string (choices allowed), an integer, a number, a boolean, or a day. Refused on a column: a
 * timestamp, a file, binary content, a derived or counted value, a secret, and a visibility gate, none of which a cell
 * can carry or a grid show. A column's name is a header's, which is read without the spaces around it, so it may have
 * none. [where] names the field.
 *
 * Theme: #DTABL.
 */
@KdrPrivate
fun tableRowsProblem(field: SchType, where: String): String? {
    val rows = field.fileRowType ?: return "$where holds a CSV table but has no row type in '${SCH.fileRows}'."
    return rowTypeProblem(rows, "$where (${SchStdKeywords.nodePlace(SCH.fileRows)})")
}

/**
 * What keeps [rows] from being a table's row type, or null when it is one: the rules [tableRowsProblem] holds a table
 * field's row type to, said of [inRows]. Also what decides whether a list of objects is edited as a grid (issue #1953,
 * `gridListRowType`): its item type passing them.
 *
 * Theme: #DTABL.
 */
fun rowTypeProblem(rows: SchType, inRows: String): String? {
    if (rows.jsonType != SCT.kObject || rows.variants != null) {
        return "$inRows must be an object whose properties are the table's columns."
    }
    if (rows.properties.isEmpty()) return "$inRows declares no columns; each of its properties is one."
    if (rows.additionalProperties || rows.additionalValueType != null) {
        return "$inRows takes undeclared properties; a table's columns are the ones it declares."
    }
    if (rows.properties.size > CSVT.maxColumns) {
        return "$inRows declares ${rows.properties.size} columns; a table has at most ${CSVT.maxColumns}."
    }
    for ((name, prop) in rows.properties) {
        val column = "$inRows: column '$name'"
        if (name.isEmpty() || name.trim() != name) return "$column has spaces around its name, which a header cannot match."
        val type = prop.valueType
        val refused = when {
            type.computed != null && name in rows.required -> "is computed, and so cannot be required of a row"
            type.jsonType == SCT.array -> choiceListProblem(type)
            !isScalarType(type.jsonType) -> "is not a string, number, integer, boolean, or list of choices"
            type.format == SFMT.dataFile || type.format == SFMT.binary -> "is a file"
            type.derived -> "is derived"
            type.counter != null -> "is numbered by a counter"
            type.unique != null -> "is unique"
            prop.sensitive -> "is a secret"
            prop.visibleWhen != null -> "is shown only by a fact ('${SCH.visibleWhen}')"
            else -> null
        }
        if (refused != null) return "$column $refused, which a cell of a CSV table cannot carry."
    }
    return computedColumnsProblem(rows, inRows)
}

/**
 * What keeps [type], a list, from being a table's column of **several choices** to a cell (issue #2011), or null when it
 * is one: its items text -- no format -- with choices (`g-options`, open or closed, or `g-optionsSource`), a cell holding
 * their values joined by `;` ([DTAB.choiceSeparator]), so no
 * choice's value may hold one; and the list itself not computed.
 *
 * Theme: #DTABL.
 */
private fun choiceListProblem(type: SchType): String? {
    val items = type.itemType
    val choices = items != null && items.jsonType == SCT.string && items.format == null &&
        (items.options != null || items.optionsSource != null)
    return when {
        !choices -> "is a list of something other than text choices ('${SCH.options}')"
        type.computed != null -> "is a computed list of choices"
        else -> items.options?.firstOrNull { DTAB.choiceSeparator in it.value }?.let {
            "has the choice '${it.value}', whose value holds the '${DTAB.choiceSeparator}' a cell joins its choices with"
        }
    }
}

/**
 * Where `g-computed` is written on what is not a table's column (issue #1952): over every store of [stores] -- each a
 * name of its owner (a client, or global) to its types by name -- each property declaring it whose type is no table
 * field's row type in any of them, as "Type 'Line' (client 'acme'), property 'total'". A row type may be declared in
 * one store and used by a table in another, so every store's tables count. Elsewhere the keyword would be accepted and
 * do nothing, a field that looks computed and is typed into; a trait's own field is computed by `computeValue` instead.
 * A walk over each type's graph -- properties, items, map values, variants, and rows -- with a set of types seen, so a
 * self-reference ends it, and a depth bound besides.
 */
fun misplacedComputedProblems(stores: Map<String?, Map<String, SchType>>): List<String> {
    val seen = HashSet<SchType>()
    val rowTypes = HashSet<SchType>()
    val holders = ArrayList<Pair<String, SchType>>()
    fun walk(type: SchType, where: String, depth: Int) {
        // Past 50 levels a schema is no form's: the parser itself stops at 20.
        if (depth > 50 || !seen.add(type)) return
        if (type.properties.values.any { it.valueType.computed != null }) holders.add(where to type)
        for ((name, prop) in type.properties) walk(prop.valueType, "$where, property '$name'", depth + 1)
        type.itemType?.let { walk(it, "$where (items)", depth + 1) }
        type.additionalValueType?.let { walk(it, "$where (map values)", depth + 1) }
        type.fileRowType?.let {
            rowTypes.add(it)
            walk(it, "$where (rows)", depth + 1)
        }
        type.variants?.let { variants ->
            variants.branches.forEachIndexed { i, branch -> walk(branch, "$where (branch ${i + 1})", depth + 1) }
            variants.defaultBranch?.let { walk(it, "$where (default branch)", depth + 1) }
        }
    }
    for ((owner, types) in stores) {
        val of = owner?.let { " (client '$it')" }.orEmpty()
        for ((name, type) in types) walk(type, "Type '$name'$of", 0)
    }
    return holders.filter { (_, type) -> type !in rowTypes }.flatMap { (where, type) ->
        type.properties.filterValues { it.valueType.computed != null }.keys.map { property ->
            "$where: property '$property' has '${SCH.computed}', which works out a column of a CSV table's row type " +
                "('${SCH.fileRows}') and does nothing elsewhere. A form's own field is computed by the 'computeValue' " +
                "function in the type's '${SCH.onWrite}'."
        }
    }
}

/**
 * What is wrong with a table's computed columns (issue #1952), or null: each expression may name only the row's other
 * columns -- by name, at the top of a path -- and no computed column may depend, through others, on itself.
 */
private fun computedColumnsProblem(rows: SchType, inRows: String): String? {
    val names = rows.properties.keys
    val dependsOn = LinkedHashMap<String, Set<String>>()
    for ((name, prop) in rows.properties) {
        val text = prop.valueType.computed ?: continue
        val paths = ScriptExpression.parse(text).paths
        val read = (paths.required + paths.optional).map { it.substringBefore('.').substringBefore('[') }.toSet()
        val unknown = read.filter { it !in names }
        if (unknown.isNotEmpty()) {
            return "$inRows: column '$name' is computed from ${unknown.joinToString(", ") { "'$it'" }}, which " +
                "${if (unknown.size == 1) "is" else "are"} not a column of this table. Its columns are: ${names.joinToString(", ")}."
        }
        if (name in read) return "$inRows: column '$name' is computed from itself."
        dependsOn[name] = read.filter { rows.properties[it]?.valueType?.computed != null }.toSet()
    }
    // A cycle among computed columns: walked as a set of columns still unresolved, each pass resolving those whose
    // computed inputs are resolved -- a loop, not a recursion, so its depth is the column count's.
    var pending = dependsOn.keys.toSet()
    while (pending.isNotEmpty()) {
        val ready = pending.filter { name -> dependsOn.getValue(name).none { it in pending } }
        if (ready.isEmpty()) {
            val cycle = pending.joinToString(", ") { "'$it'" }
            return "$inRows: columns $cycle are computed from each other, so none can be worked out."
        }
        pending = pending - ready.toSet()
    }
    return null
}

/**
 * Reads a [SFMT.user] field's `g-userLabels` (issue #1937), or nothing when the type is no such field. Refuses, naming
 * [where]: the keyword on any other type, where it would constrain nothing; the format on a type that is not a string,
 * since a user is named by an id held as text; and labels that are not a list of words, or that name one label twice.
 * A label is matched as written, case and all, as a user's labels are.
 */
@KdrPrivate
fun parseUserField(where: String, map: Map<String, Any?>, jsonType: String?, format: String?): List<String> {
    val raw = map[SCH.userLabels]
    val isField = jsonType == SCT.string && isUserFormat(format)
    if (!isField) {
        if (raw != null) {
            throw schemaFault(
                SchemaError.notApplicable,
                "$where has '${SCH.userLabels}', which applies to a string of format '${SFMT.user}'. It would constrain " +
                    "nothing here.",
            )
        }
        if (isUserFormat(format)) {
            throw schemaFault(
                SchemaError.notApplicable,
                "$where has format '${SFMT.user}', which names a user by their id and so is a string; this type is " +
                    "'${jsonType ?: "untyped"}'.",
            )
        }
        return emptyList()
    }
    if (raw == null) return emptyList()
    val labels = (raw as? List<*>)?.map { it.toOptStr()?.trim() }
    if (labels == null || labels.any { it.isNullOrEmpty() }) {
        throw schemaFault(
            SchemaError.badValue,
            "$where sets '${SCH.userLabels}' to ${describeSchemaValue(raw)}; it must be a list of labels, each a word or more.",
        )
    }
    labels.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
        throw schemaFault(SchemaError.badValue, "$where names '${it.key}' twice in '${SCH.userLabels}'.")
    }
    // A templated label (`region-${region}`) is rendered against the trait entry's data, so it has to parse.
    for (label in labels.filterNotNull().filter(UserFieldLabels::isTemplate)) {
        label.checkTemplateSyntax().firstOrNull()?.let {
            throw schemaFault(
                SchemaError.badValue,
                "$where has the label '$label' in '${SCH.userLabels}', which is not a template that parses: ${it.message}",
            )
        }
    }
    return labels.map { it!! }
}

/**
 * Reads `g-writers` (issue #1937): true only on a `g-derived` array whose items are inline [SFMT.user] fields, which the
 * server fills with everyone who changes the rest of the entry. Refuses, naming [where], any other value, and the keyword
 * anywhere else: on a field that is not derived, a caller could write the list itself.
 */
fun parseWriters(where: String, map: Map<String, Any?>, jsonType: String?, itemType: SchType?, itemRefName: String?): Boolean {
    val raw = map[SCH.writers] ?: return false
    if (raw != true) {
        throw schemaFault(SchemaError.badValue, "$where sets '${SCH.writers}' to ${describeSchemaValue(raw)}; it is true or left out.")
    }
    val userItems = jsonType == SCT.array && itemRefName == null && itemType?.jsonType == SCT.string && isUserFormat(itemType.format)
    if (!userItems) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.writers}', which applies to a list whose items are strings of format '${SFMT.user}': the " +
                "people who wrote the entry.",
        )
    }
    if (!map[SCH.derived].let { it == true || it is Map<*, *> }) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.writers}' but is not '${SCH.derived}': the server fills the list, so no caller may supply it.",
        )
    }
    return true
}

/**
 * Reads a [SFMT.dataFile] field's `g-fileKinds` and `g-fileMaxSize` (issue #1834), or nothing when the type is no such
 * field. Refuses, naming [where]:
 *
 * - either keyword on any other type, where it would constrain nothing;
 * - such a field without its kinds, or with an empty list -- a file field that takes no kind takes nothing;
 * - a kind that is not one of the kernel's data kinds (`FileKinds.kinds`), or one named twice;
 * - [FKIND.csv], a table's kind, beside any other kind, or without the table's rows ([SCH.fileRows]) -- see
 *   [parseDataTable];
 * - a largest size that is not a whole number above zero, or that is above every one of its kinds' own largest, where
 *   it would constrain nothing.
 *
 * Theme: #DFILE, #DTABL.
 */
@KdrPrivate
fun parseDataFile(where: String, map: Map<String, Any?>, jsonType: String?, format: String?): Pair<List<FileKind>, Long?> {
    val rawKinds = map[SCH.fileKinds]
    val rawMax = map[SCH.fileMaxSize]
    val isField = jsonType == SCT.string && isDataFileFormat(format)
    if (!isField) {
        val stray = listOf(
            SCH.fileKinds to rawKinds, SCH.fileMaxSize to rawMax, SCH.fileRows to map[SCH.fileRows],
            SCH.fileMaxRows to map[SCH.fileMaxRows],
        ).firstOrNull { it.second != null }
        if (stray != null) {
            throw schemaFault(
                SchemaError.notApplicable,
                "$where has '${stray.first}', which applies to a string of format '${SFMT.dataFile}'. It would " +
                    "constrain nothing here.",
            )
        }
        if (isDataFileFormat(format)) {
            throw schemaFault(
                SchemaError.notApplicable,
                "$where has format '${SFMT.dataFile}', which names a file by its id and so is a string; this type is " +
                    "'${jsonType ?: "untyped"}'.",
            )
        }
        return emptyList<FileKind>() to null
    }
    val names = (rawKinds as? List<*>)?.map { it.toOptStr() }
    val known = FileKinds.kinds.joinToString(", ") { it.id }
    if (names.isNullOrEmpty() || names.any { it == null }) {
        throw schemaFault(
            SchemaError.badValue,
            "$where is a file field (format '${SFMT.dataFile}') and must name the kinds of file it holds in " +
                "'${SCH.fileKinds}', a list of: $known.",
        )
    }
    val kinds = names.map { id ->
        FileKinds.byId(id!!) ?: throw schemaFault(
            SchemaError.badValue,
            "$where names '$id' in '${SCH.fileKinds}', which is not a kind of file a field may hold. The kinds are: $known.",
        )
    }
    names.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.let {
        throw schemaFault(SchemaError.badValue, "$where names '${it.key}' twice in '${SCH.fileKinds}'.")
    }
    if (FKIND.csv in names) {
        if (names.size > 1) {
            throw schemaFault(
                SchemaError.badValue,
                "$where names '${FKIND.csv}' beside other kinds in '${SCH.fileKinds}'. A field holding a CSV table " +
                    "holds only that: its rows are checked against the table's columns, which no other kind has.",
            )
        }
        if (map[SCH.fileRows] == null) {
            throw schemaFault(
                SchemaError.badValue,
                "$where holds a CSV table ('${FKIND.csv}') but declares no '${SCH.fileRows}', the type of one of its " +
                    "rows, whose properties are the table's columns.",
            )
        }
    }
    if (rawMax == null) return kinds to null
    val max = (rawMax as? Number)?.toDouble() ?: rawMax.toOptStr()?.toDoubleOrNull()
    if (max == null || max < 1 || max != kotlin.math.floor(max)) {
        throw schemaFault(
            SchemaError.badValue,
            "$where sets '${SCH.fileMaxSize}' to ${describeSchemaValue(rawMax)}; it must be a whole number of bytes above zero.",
        )
    }
    val largest = kinds.maxOf { it.maxSize }
    if (max > largest) {
        throw schemaFault(
            SchemaError.badValue,
            "$where sets '${SCH.fileMaxSize}' to ${max.toLong()} bytes, above the largest its kinds allow ($largest " +
                "bytes, for ${kinds.filter { it.maxSize == largest }.joinToString(", ") { it.label }}). It would " +
                "constrain nothing there.",
        )
    }
    return kinds to max.toLong()
}

/**
 * Parses the custom `options` construct: a list whose entries are each a `{value, label}` map or a **bare value**
 * (issue #816), mixed as the author likes. A bare value, and a map with no `label`, is labeled by its value -- the
 * same two forms the narrowing check reads. An entry that is neither -- a map without a `value`, a list, a null --
 * fails the parse, naming its position, rather than being dropped: `["a","b"]` once parsed to an empty closed list
 * that refused every value. A map may also say the sibling value it belongs to ([SCH.optionOf], issue #2169).
 *
 * **A plain string, or a number, may carry one** (issues #815, #2169). On any other declared type a closed list
 * rejected every correctly typed value, and on a date or binary format it was never consulted at all, since those
 * return before the choice check. Both are refused rather than left to misbehave. An **untyped** field may carry one:
 * the list itself says the value is text, and it is checked as such. On an `integer` or `number` field each value
 * must be a number of that type, and is kept as its text ([choiceText]), which is what the validator compares a number
 * by.
 */
@KdrPrivate
fun parseOptions(where: String, raw: Any?, jsonType: String?, format: String?): List<SchOption>? {
    if (raw !is List<*>) return null
    val numeric = jsonType == SCT.integer || jsonType == SCT.number
    if (jsonType != null && jsonType != SCT.string && !numeric || isNonTextFormat(format)) {
        val actual = if (jsonType == SCT.string) "a '$format' string" else "'$jsonType'"
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.options}', which apply to a plain string or a number, and this type is $actual. A list " +
                "here would refuse every value or check none.",
        )
    }
    return raw.mapIndexed { i, entry ->
        val written = when (entry) {
            is Map<*, *> -> entry[SCH.value].takeIf { it is String || it is Number || it is Boolean }.toOptStr()
            is String, is Number, is Boolean -> entry.toOptStr()
            else -> null
        } ?: throw schemaFault(
            SchemaError.badValue,
            "$where has '${SCH.options}' entry ${i + 1}, which is neither a value nor a " +
                "{'${SCH.value}', '${SCH.label}'} object with a '${SCH.value}'.",
        )
        val value = if (numeric) numberChoice(where, i, written, whole = jsonType == SCT.integer) else written
        val of = (entry as? Map<*, *>)?.get(SCH.optionOf)?.takeIf { it is String || it is Number || it is Boolean }.let(::choiceText)
        SchOption(value, (entry as? Map<*, *>)?.get(SCH.label).toOptStr() ?: value, of)
    }
}

/** [written], choice [i] of a number field, as the number's text ([choiceText]); refused when it is no such number. */
private fun numberChoice(where: String, i: Int, written: String, whole: Boolean): String {
    val number: Number? = written.trim().toLongOrNull() ?: written.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    val fits = number != null && (!whole || number is Long || number.toDouble() == kotlin.math.floor(number.toDouble()))
    if (number == null || !fits) {
        val kind = if (whole) "a whole number" else "a number"
        throw schemaFault(SchemaError.badValue, "$where has '${SCH.options}' entry ${i + 1}, '$written', which is not $kind.")
    }
    return choiceText(if (whole) number.toLong() else number)!!
}

/**
 * Reads `g-optionsBy` (issue #2169): the sibling property whose value decides which choices are offered. Refused on a
 * field with no choices, written or sourced, where it would decide nothing; that it names a sibling is [checkOptionsBy]'s.
 */
@KdrPrivate
fun parseOptionsBy(where: String, map: Map<String, Any?>): String? {
    val raw = map[SCH.optionsBy] ?: return null
    val sibling = (raw as? String)?.trim()?.ifEmpty { null }
        ?: throw schemaFault(SchemaError.badValue, "$where has '${SCH.optionsBy}' $raw, which is not a property's name.")
    if (map[SCH.options] == null && map[SCH.optionsSource] == null) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.optionsBy}' and no choices ('${SCH.options}' or '${SCH.optionsSource}'): it would decide " +
                "nothing.",
        )
    }
    return sibling
}

/**
 * Refuses a property of [properties] whose `g-optionsBy` (issue #2169), on it or on its list's items, names no other
 * property of the same object: the value its choices follow would never be found.
 */
@KdrPrivate
fun checkOptionsBy(where: String, properties: Map<String, SchProperty>) {
    for ((name, prop) in properties) {
        // A `$ref` field's type is bound only once every type is parsed; a shared type naming one object's sibling is
        // no use anyway, so the keyword is read where the field's type is written.
        if (prop.refName != null) continue
        val by = followedBy(prop.valueType) ?: continue
        if (by == name || by !in properties) {
            throw schemaFault(
                SchemaError.badValue,
                "$where property '$name' has '${SCH.optionsBy}' '$by', which is not another property of the same object. " +
                    "Name the property whose value its choices follow.",
            )
        }
    }
}

/** The property [type]'s choices, or its list's items', follow (`g-optionsBy`, issue #2169), or null when they follow none. */
@KdrPrivate
fun followedBy(type: SchType): String? = type.optionsBy ?: type.itemType?.optionsBy

/**
 * What is wrong with what [type]'s properties' choices follow (issue #2169), each `$ref` bound, or null: a list or an
 * object, which holds no one value for a choice to belong to, so that none would ever be offered; or a way back to the
 * property itself, whose choices would then wait on their own value. That each names a sibling is [checkOptionsBy]'s.
 */
@KdrPrivate
fun followedProblem(type: SchType, where: String): String? {
    for ((name, prop) in type.properties) {
        val by = followedBy(prop.valueType) ?: continue
        val followed = type.properties[by]?.valueType ?: continue
        if (followed.jsonType == SCT.array || followed.jsonType == SCT.kObject) {
            return "$where property '$name' has '${SCH.optionsBy}' '$by', which is ${if (followed.jsonType == SCT.array) "a list" else "an object"}. " +
                "Choices follow a property that holds one value."
        }
        val passed = mutableSetOf(name)
        var at: String? = by
        while (at != null) {
            if (!passed.add(at)) {
                return "$where property '$name' has '${SCH.optionsBy}' '$by', which leads back to '$at'. Choices that follow " +
                    "one another in a circle would each wait on the other."
            }
            at = type.properties[at]?.valueType?.let(::followedBy)
        }
    }
    return null
}

/**
 * Reads JSON Schema `const`, or null when absent. Refused on a date or binary format (issue #815): those fields
 * are validated by parsing or passed through before the `const` check is reached, so it would constrain nothing.
 */
@KdrPrivate
fun parseConst(where: String, raw: Any?, jsonType: String?, format: String?): Any? {
    if (raw != null && jsonType == SCT.string && (isNonTextFormat(format))) {
        throw schemaFault(
            SchemaError.notApplicable,
            "$where has '${SCH.const}' on a '$format' string, which is never compared against it. It would " +
                "constrain nothing there.",
        )
    }
    return raw
}

/**
 * Parses the custom `g-errors` construct: a map from error key to the message that failure should show.
 *
 * **Every key is checked here, and an unrecognized one fails the parse** rather than being ignored. A message
 * filed under a misspelled code is silent in the worst way — the schema looks like it says something, and the
 * only symptom is the framework's own wording turning up where "custom copy" was expected. The valid keys are a
 * small closed set, so saying which one is wrong costs nothing. This is the same reasoning that puts named
 * functions on the builder: from code the mistake is unwriteable, and this catches the documents that did not
 * come through it.
 *
 * A value that is not a string is skipped rather than rejected: the object form is reserved for a future
 * markdown-fragment reference (`{"fragment": "score.required"}`), so a document using it early degrades to
 * the built-in wording instead of failing to load.
 */
@KdrPrivate
fun parseErrorMessages(raw: Any?, typeName: String?): Map<String, String> =
    readErrorMessages(raw, typeName).orThrow { KdrException(it) }

/**
 * [parseErrorMessages] without the throw (issue #909): the messages, or the first key that names no failure code
 * as a [SchemaError.badValue] problem located at that key -- for a layout's error override, which collects its
 * problems rather than stopping at one.
 */
@KdrPrivate
fun readErrorMessages(raw: Any?, typeName: String?): Parsed<Map<String, String>> {
    if (raw !is Map<*, *>) return Parsed.Ok(emptyMap())
    val out = LinkedHashMap<String, String>(raw.size)
    for ((k, v) in raw) {
        val key = k.toOptStr() ?: continue
        if (key != SCH.errorDefault && SchFailCode.entries.none { it.name == key }) {
            val valid = (SchFailCode.entries.map { it.name } + SCH.errorDefault).joinToString(", ")
            return Parsed.failed(
                SchemaError.badValue,
                "'${SCH.errors}'${typeName?.let { " on '$it'" } ?: ""} names '$key', which is not a failure " +
                    "code. Valid keys: $valid.",
                ProblemLocation(path = key),
            )
        }
        v.toOptStr()?.let { out[key] = it }
    }
    return Parsed.Ok(out)
}

@KdrPrivate
fun parseProperty(name: String, map: Map<String, Any?>, state: SchParseState, depth: Int): SchProperty {
    state.enter("${SCH.properties}.$name")
    val ref = map[SCH.dRef].toOptStr()
    if (ref != null) {
        // The keywords on the property itself, which a `$ref` property's target never sees (issue #822); the
        // refused standard ones (issue #823), which would otherwise be ignored beside a `$ref`; and the standard
        // ones read here -- its description, its title, the `$ref` itself (issue #1053). Only beside a `$ref`: an
        // inline property's own map is the node `parseNode` is handed below, which runs the same three checks.
        SchGKeywords.problems("Property '$name'", map).firstOrNull()?.let { throw it.toException() }
        refusedKeywordProblem("Property '$name'", map)?.let { throw it.toException() }
        SchStdKeywords.problems("Property '$name'", map).firstOrNull()?.let { throw it.toException() }
    }
    val description = map[SCH.description].toOptStr()
    // On the property, not only its value type -- see [SchProperty.title] for why a `$ref` field needs its own.
    val title = map[SCH.title].toOptStr()
    // Read before the $ref/inline split so an edit's `data` -- a $ref -- carries it too (issue #487).
    val optionalContents = map[SCH.optionalContents] == true
    // Read before the split too (issue #540): a hint beside a `$ref` belongs to the site, not the shared target.
    val presentation = map[SCH.presentation].toOptStr()
    // Read before the split too (issue #564): a visibility gate beside a `$ref` belongs to the use site, and it
    // must reach the parsed property so the frontend -- which re-parses the served schema -- can evaluate it.
    val visibleWhen = map[SCH.visibleWhen].toOptStr()
    // Read before the split too (issue #1168): a secret beside a `$ref` is this use's.
    val sensitive = map[SCH.sensitive] == true
    if (ref != null) {
        // What this use of the type says about itself is read above; anything else would do nothing (issue #990).
        refSiblingProblem("Property '$name'", map, propertyRefKeys)?.let { throw it.toException() }
        val prop = SchProperty(name, description, refTargetName(ref), title, optionalContents, presentation, visibleWhen, sensitive)
        state.pendingRefs.add(PendingRef(prop, state.path().orEmpty())) // valueType bound in the resolution pass
        state.exit()
        return prop
    }
    val prop = SchProperty(
        name, description, refName = null, title = title, optionalContents = optionalContents,
        presentation = presentation, visibleWhen = visibleWhen, sensitive = sensitive,
    )
    prop.valueType = parseNode(null, map, state, depth + 1, where = "Property '$name'")
    state.exit()
    return prop
}

/**
 * The keys any `$ref` may carry beside it (issue #990): annotations about this use of the type, which change nothing
 * the type means -- a description and a title.
 */
private val refAnnotationKeys: Set<String> = setOf(SCH.dRef, SCH.description, SCH.title)

/**
 * The keys a **property** may carry beside its `$ref`: the annotations, and what the property says about its own use
 * of the type, which [parseProperty] reads before the `$ref` is followed (issues #487, #540, #564).
 */
private val propertyRefKeys: Set<String> =
    refAnnotationKeys + setOf(SCH.optionalContents, SCH.presentation, SCH.visibleWhen, SCH.sensitive)

/**
 * A `$ref` in [map] at [where] with schema keys beside it, or null when it has none (issue #990). The parser takes a
 * `$ref` alone, so a key such as `properties`, `type` or `maxLength` written beside one used to parse clean and do
 * nothing -- the failure the layout parser was written to refuse, and an easy one for anyone who knows a schema
 * dialect where `$ref` siblings merge into the target. [allowed] are the keys this site reads; a `$comment`, another
 * off-contract `$`-annotation and a `_`-prefixed key pass, as the validator lets them.
 */
fun refSiblingProblem(where: String, map: Map<String, Any?>, allowed: Set<String>): Problem? {
    val extra = map.keys.filter { key ->
        key !in allowed && key != SCH.dComment && !key.startsWith("_") &&
            !(key.startsWith("$") && key !in reservedSchemaKeys)
    }
    if (extra.isEmpty()) return null
    val keys = extra.joinToString(", ") { "'$it'" }
    return Problem(
        SchemaError.refSibling,
        "$where has $keys beside its '${SCH.dRef}', which would do nothing: a '${SCH.dRef}' takes its type whole. To " +
            "change the type, declare a named type that extends it with '${SCH.extends}', and refer to that.",
    )
}

@KdrPrivate
fun parseRequired(raw: Any?): Set<String> =
    if (raw is List<*>) raw.mapNotNullTo(LinkedHashSet()) { it.toOptStr() } else emptySet()

/** Extracts the type name from a `$ref` like "#/${'$'}defs/core.Count". */
@KdrPrivate
fun refTargetName(ref: String): String {
    val prefix = "#/${SCH.dDefs}/"
    return if (ref.startsWith(prefix)) ref.substring(prefix.length) else ref
}
