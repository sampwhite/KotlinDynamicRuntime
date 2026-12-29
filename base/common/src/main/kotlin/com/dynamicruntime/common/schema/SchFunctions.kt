package com.dynamicruntime.common.schema

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GU
import com.dynamicruntime.common.util.ScriptExpression
import com.dynamicruntime.common.util.jsonEquals
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.context.KdrCxtBase

/**
 * The `base:common` half of a schema function kind (issue #1501): the Kotlin that turns a kernel [SchFunctionUsage]
 * -- a `{fn, ...}` object in a type's `g-onWrite` -- into a runnable function, as a `WfFunctionCreation` does for a
 * workflow's. "Definition is data, computation is Kotlin": a type declares the usage, which a stored or
 * client-designed type can do as well as source code, and a component registers the kind
 * (`SchemaCollector.addSchemaFunction`).
 *
 * A kind declares the schema of its usages' settings ([initDataTypeName], [initDataDefs]), which is what a usage is
 * validated against and what the catalog publishes, so the two cannot disagree.
 */
interface SchFunctionCreation {
    /** The discriminator this builds -- the `fn` of the usages it handles, unique across every schema function kind. */
    val fn: String

    /** The life-cycle event functions of this kind run at; a usage of it is listed under that event's keyword. */
    val event: SchEventType

    /** The qualified name of the type a usage's settings are validated against, and published under. */
    val initDataTypeName: String

    /** The `$defs` declaring [initDataTypeName] and anything it references, each under its qualified name. */
    fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?>

    /**
     * The runnable function [usage] declares on [dataType]: its settings validated against [initDataTypeName], and
     * held to the type it runs on (a property it names must be one the type declares, say). Throws a
     * [KdrException] saying what is wrong, which the check reports ([writeFunctionProblems]) and the run skips.
     */
    fun create(cxt: KdrCxt, usage: SchFunctionUsage, dataType: SchType): SchFunction

    /**
     * Whether a page may run functions of this kind itself (issue #2126), over what is typed, before the save does: the kernel
     * has the code ([SchType.pageFunctions]), and it needs nothing but the object's own data. Not so of a kind that reads the
     * server's clock, or other users. A kind that does not say is the server's alone.
     */
    val runsInPage: Boolean get() = false
}

/** A resolved, runnable schema function (issue #1501): what a [SchFunctionCreation] builds from a usage. */
interface SchFunction {
    /** The kind it was built from -- its usage's `fn`. */
    val fn: String

    /** Run order within its list -- lower first, ties keeping the order written. */
    val priority: Int
}

/** A function of the [SchEventType.write] event (issue #1501): runs on an object's data each time it is written. */
interface SchWriteFunction : SchFunction {
    /** The properties it writes, so that two functions writing one property are caught when the type is checked. */
    val writes: Set<String>

    /**
     * The top-level properties it reads, so that one reading what it or a function after it writes -- a value not
     * yet computed, or a cycle that would change the data on every write -- is caught when the type is checked.
     */
    val reads: Set<String>

    /**
     * Whether it reads the zone or the clock, as a script's date functions do ([ScriptExpression.readsEnv]), so that a page may
     * come to another value than the save (issue #2126).
     */
    val readsEnv: Boolean get() = false

    /**
     * The data to store, from [data] as the write has it -- an edit already merged, the functions listed before this
     * one already run, a day or a moment as the text it is stored as. [stored] is the entry as stored before this write, or
     * null when there is none (a create, an import), for a function whose value depends on what it held before (issue
     * #2032); a recompute passes the stored data as both.
     *
     * A function that has no value to store clears what it writes. When the reason is more than an answer not given yet -- a
     * division by zero, or a result its field does not take -- one that computes a value also gives a [SchWriteFault] to
     * [faults], and the write decides what becomes of it ([runWriteFunctions]). It never throws for one.
     */
    fun onWrite(
        cxt: KdrCxt,
        data: Map<String, Any?>,
        stored: SchStoredData?,
        faults: MutableList<SchWriteFault>,
    ): Map<String, Any?>
}

/**
 * An entry's data as stored before a write (issue #2177), as a write function is handed it. [data] is what was stored.
 * [computedNow] is that data with the functions before this one run over it, which is worked out only when it is read: a
 * formula may have been corrected since the entry was stored, and a function that asks what was already so before the write
 * should get the same answer whether or not a recompute came first.
 */
class SchStoredData(val data: Map<String, Any?>, compute: () -> Map<String, Any?>) {
    val computedNow: Map<String, Any?> by lazy(LazyThreadSafetyMode.NONE, compute)
}

/** One usage's outcome on a type: the function it resolves to, or why it cannot run there. */
class SchFunctionResolution(val usage: SchFunctionUsage, val function: SchWriteFunction?, val problem: String?)

/**
 * Each of [dataType]'s `g-onWrite` usages resolved against the registered [creations] (issue #1501), in run order: a
 * usage that names no kind, a kind nobody registered, a kind of another event, or settings its kind refuses resolves to
 * a problem; so does one writing a property an earlier function already writes, since the two would race for it, and
 * one reading a property that it or a function after it writes. A function may read what an earlier one wrote, so
 * the values follow from the data in one pass: no order of writes or recomputes changes what is stored.
 */
fun resolveWriteFunctions(
    cxt: KdrCxt,
    creations: Map<String, SchFunctionCreation>,
    dataType: SchType,
): List<SchFunctionResolution> {
    val written = HashSet<String>()
    val resolved = dataType.onWrite.map { usage ->
        val fn = usage.fn
        val creation = fn?.let { creations[it] }
        fun refused(problem: String) = SchFunctionResolution(usage, null, problem)
        when {
            fn == null -> refused("A '${SCH.onWrite}' function names no kind; each says which it is in '${SFU.fn}'.")
            creation == null -> refused(
                "A '${SCH.onWrite}' function names the kind '$fn', which no component registered" +
                    (if (creations.isEmpty()) "." else " (known: ${creations.keys.sorted().joinToString(", ")})."),
            )
            creation.event != SchEventType.write -> refused(
                "'$fn' is a function of the ${creation.event.name} event, so it belongs under '${creation.event.keyword}', " +
                    "not '${SCH.onWrite}'.",
            )
            else -> try {
                val function = creation.create(cxt, usage, dataType) as SchWriteFunction
                val clash = function.writes.firstOrNull { it in written }
                if (clash != null) {
                    refused("'$fn' writes '$clash', which a function listed before it already writes.")
                } else {
                    written.addAll(function.writes)
                    SchFunctionResolution(usage, function, null)
                }
            } catch (e: KdrException) {
                refused(e.message ?: "'$fn' cannot run on this type.")
            }
        }
    }
    // A second pass, once every function's writes are known: what each reads must already be computed when it runs.
    val writtenBefore = HashSet<String>()
    return resolved.map { r ->
        val function = r.function ?: return@map r
        val pending = function.reads.firstOrNull { it in written && it !in writtenBefore }
        writtenBefore.addAll(function.writes)
        when (pending) {
            null -> r
            in function.writes -> SchFunctionResolution(r.usage, null, "'${function.fn}' reads '$pending', the value it computes.")
            else -> SchFunctionResolution(
                r.usage,
                null,
                "'${function.fn}' reads '$pending', which a function after it computes; list that one first, by " +
                        "'${SFU.priority}' or by order.",
            )
        }
    }
}

/**
 * What is wrong with the `g-onWrite` functions of each of [names] in [types] (issue #1501), as `(type name, message)`
 * pairs, for the caller to report as its config problems: a usage [resolveWriteFunctions] refuses, and -- since the
 * functions run where a trait's data is written and nowhere else -- functions on a type that is no trait's data type.
 * A refused usage is skipped when the type is written ([runWriteFunctions]), and the type's other functions run.
 */
fun writeFunctionProblems(
    cxt: KdrCxt,
    creations: Map<String, SchFunctionCreation>,
    types: Map<String, SchType>,
    names: Collection<String>,
): List<Pair<String, String>> {
    val traitDataTypes = GU.entryKinds.flatMap { kind ->
        types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]?.variants?.branches.orEmpty()
            .mapNotNull { it.properties[GE.data]?.valueType }
    }.toSet()
    val out = mutableListOf<Pair<String, String>>()
    for (name in names) {
        val type = types[name] ?: continue
        if (type.onWrite.isEmpty()) continue
        if (type !in traitDataTypes) {
            out.add(
                name to "Type '$name' declares '${SCH.onWrite}' functions, which run only where a trait's data is " +
                    "written, and it is no trait's data type.",
            )
            continue
        }
        resolveWriteFunctions(cxt, creations, type).forEach { r -> r.problem?.let { out.add(name to "Type '$name': $it") } }
    }
    return out
}

/**
 * Which of [dataType]'s `g-onWrite` usages a page may work out (issue #2126), before the save does. One may when:
 *
 * - its kind says so ([SchFunctionCreation.runsInPage]) and it reads neither a zone nor the clock ([SchWriteFunction.readsEnv]);
 * - everything it reads is entered, or is itself such a value. A property another function writes, one the server
 *   fills some other way (`g-derived`), and a counter's are not.
 *
 * Whether the inputs are on the page is the page's to check, since it is not so for every viewer or form.
 */
fun pageFunctionUsages(cxt: KdrCxt, creations: Map<String, SchFunctionCreation>, dataType: SchType): List<SchFunctionUsage> {
    val resolved = resolveWriteFunctions(cxt, creations, dataType)
    val written = resolved.flatMap { it.function?.writes.orEmpty() }.toSet()
    val inPage = HashSet<String>()
    fun onPage(property: String): Boolean {
        if (property in written) return property in inPage
        val type = dataType.properties[property]?.valueType ?: return false
        return !type.derived && type.counter == null
    }
    return resolved.mapNotNull { r ->
        val function = r.function ?: return@mapNotNull null
        val may = creations[function.fn]?.runsInPage == true && !function.readsEnv && function.reads.all(::onPage)
        if (!may) return@mapNotNull null
        inPage.addAll(function.writes)
        r.usage
    }
}

/** [pageFunctionUsages] of each of [types] that lists functions, by its name: what a schema store marks where it is served. */
fun pageFunctionsByType(
    cxt: KdrCxt,
    creations: Map<String, SchFunctionCreation>,
    types: Map<String, SchType>,
): Map<String, List<SchFunctionUsage>> =
    types.filterValues { it.onWrite.isNotEmpty() }.mapValues { pageFunctionUsages(cxt, creations, it.value) }.filterValues { it.isNotEmpty() }

/**
 * [defs] with each usage in [inPage], by its type's name, marked as one a page may work out ([SFU.inPage], issue #2126).
 * Non-destructive, and a type with none is returned as it is.
 */
fun withPageFunctions(defs: Map<String, Any?>, inPage: Map<String, List<SchFunctionUsage>>): Map<String, Any?> {
    if (inPage.isEmpty()) return defs
    return defs.mapValues { (name, body) ->
        val marked = inPage[name]?.map { it.initData } ?: return@mapValues body
        val type = body.toJsonMapOrEmpty()
        type + (SCH.onWrite to type[SCH.onWrite].toJsonListOrEmpty().map { usage ->
            if (usage in marked) usage.toJsonMapOrEmpty() + (SFU.inPage to true) else usage
        })
    }
}

/** What a skipped `g-onWrite` function's config problem says the node does instead. */
const val skippedWriteFunction = "Skipping that function; the type's other functions run."

/**
 * [data] with [functions] run over it in order (issue #1501), each seeing what the ones before it wrote, and the entry's
 * [stored] data as it was before the write ([SchWriteFunction.onWrite]). A function that throws despite its contract is
 * logged and its properties cleared, so a write is never failed by one.
 *
 * **A value that cannot be stored** ([SchWriteFault], issue #2176) goes to [faults], for a save to be refused with. A write is
 * to answer only for what it changes, though (issue #2139): where the entry was stored already, and everything the function
 * reads is as it was, the fault is the configuration's or an older one. What the function writes is then left as stored, and
 * the fault only logged. That is always so at a recompute, which has nobody to refuse. With no [faults] to add to, every
 * fault is only logged.
 *
 * Each is given days and moments as the text they are stored as (issue #2177). A save has them coerced and a recompute
 * reads them back from JSON, and an expression compares two texts but refuses two dates, so a condition such as
 * `startDay == endDay` would otherwise come out only at the recompute.
 */
fun runWriteFunctions(
    cxt: KdrCxt,
    functions: List<SchWriteFunction>,
    data: Map<String, Any?>,
    stored: Map<String, Any?>?,
    faults: MutableList<SchWriteFault>? = null,
): Map<String, Any?> {
    var out = data
    for ((i, function) in functions.withIndex()) {
        val sofar = datesAsStored(out)
        val before = stored?.let {
            // A recompute, which passes the stored data as both, has just worked it out.
            SchStoredData(it) { if (it === data) sofar else runWriteFunctions(cxt, functions.take(i), it, it) }
        }
        val found = mutableListOf<SchWriteFault>()
        out = try {
            function.onWrite(cxt, sofar, before, found)
        } catch (e: Exception) {
            LogSchema.warn(cxt) { "The '${function.fn}' write function failed; clearing ${function.writes}: ${e.message}" }
            out - function.writes
        }
        if (found.isEmpty()) continue
        val asBefore = before != null && function.reads.all { jsonEquals(sofar[it], before.computedNow[it]) }
        if (asBefore) out = out - function.writes + before.data.filterKeys { it in function.writes }
        if (faults != null && !asBefore) {
            faults.addAll(found)
        } else {
            LogSchema.warn(cxt) {
                "'${function.fn}' has no value to store, so it is ${if (asBefore) "left as stored" else "cleared"}: " +
                    found.joinToString("; ") { "${it.failure.path}: ${it.failure.message}" }
            }
        }
    }
    return out
}

/**
 * [usage]'s settings validated and coerced against [type], or a thrown [KdrException] naming the kind and **every**
 * failure -- the step every [SchFunctionCreation.create] opens with, so the wording is one for every kind.
 */
fun validatedFunctionSettings(type: SchType, usage: SchFunctionUsage, fn: String): Map<String, Any?> {
    val result = coerceAndValidate(type, usage.initData)
    if (result.failures.isNotEmpty()) {
        throw KdrException.mkConv(
            "'$fn' settings are invalid: " +
                result.failures.joinToString("; ") { "${it.path.ifEmpty { "(root)" }}: ${it.message}" },
        )
    }
    return result.value.toJsonMapOrEmpty()
}

/**
 * What keeps [target] from holding a write function's [what] on [dataType] (issues #1501, #1883), or null: it must be a
 * property the type declares, `g-derived` -- so no caller supplies it, which also keeps it out of the type's key, since
 * a key field may not be derived (issue #1521) and a computed value can then never move an entry to another key -- and
 * not gated by `g-visibleWhen`, whose question is who may change it, while a function changes it for everyone. The
 * rule every kind that stores a value in a property holds its target to.
 */
fun derivedTargetProblem(dataType: SchType, target: String, what: String): String? {
    val prop = dataType.properties[target] ?: return "the type declares no property '$target' to store the $what in."
    if (!prop.valueType.derived) {
        return "'$target' is not '${SCH.derived}', so a caller could supply it and this would overwrite what they sent."
    }
    if (prop.visibleWhen != null) {
        return "'$target' is gated by '${SCH.visibleWhen}', which decides who may change it; this changes it for everyone."
    }
    return null
}

/**
 * Whether [path] (dotted) names a property [type] declares, drilling through declared object properties: what a write
 * function's script may read. A step into a value whose type declares no properties -- a map, a list, an untyped value
 * -- is not judged further.
 */
fun declaresPath(type: SchType, path: String): Boolean {
    var at = type
    for (segment in path.split('.')) {
        if (at.properties.isEmpty()) return true
        at = at.properties[segment]?.valueType ?: return false
    }
    return true
}

/**
 * A function kind's settings type ([SchFunctionCreation.initDataTypeName]), parsed from its definitions once and kept:
 * the schema is a constant of the runtime. Volatile, since boots, reloads, and trials resolve on their own threads; a
 * race only parses it twice.
 */
class SchInitTypeCache(private val creation: SchFunctionCreation) {
    @Volatile
    private var parsed: SchType? = null

    fun get(cxt: KdrCxt): SchType =
        parsed ?: parseSchemaTypes(creation.initDataDefs(cxt)).getValue(creation.initDataTypeName).also { parsed = it }
}
