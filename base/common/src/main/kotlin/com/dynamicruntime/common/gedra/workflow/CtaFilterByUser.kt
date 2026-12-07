package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.traitDataTypeIn
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.schemaDefs
import com.dynamicruntime.common.user.UserFieldLabels
import com.dynamicruntime.common.user.UserFieldUsers
import com.dynamicruntime.common.user.UserFields
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.user.fieldAtPath
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/** The `ctaFilterByUser` function's name, its initialization-data fields, and its schema names (issue #1937). */
@Suppress("ConstPropertyName")
object CFU {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "ctaFilterByUser"

    /** The trait whose entry data is read. Any trait of the form, not only one the task collects. */
    const val trait = "trait"

    /** A dotted path into the trait entry's data, to a field naming a user (format `gedra-user`). */
    const val valuePath = "valuePath"

    /**
     * The client's fact that holds for the user the field names, and for nobody else: `isAssignedAdjuster`. The client
     * declares it, as it declares a fact a `userHasLabel` function gives, and the [filter] may name it.
     */
    const val fact = "fact"

    /**
     * The CTA filter while a user is assigned, a cfact expression naming only facts about the person and the [fact]:
     * `isAssignedAdjuster|kdr:hasAdminLevel` keeps an override for a manager. Optional; the [fact] alone by default.
     */
    const val filter = "filter"

    /** The filter's label, a template saying who the CTA waits on while a user is assigned. Optional. */
    const val label = "label"

    /**
     * The `{filter, label?}` used when the field names nobody, or nobody who qualifies -- an active user holding the
     * labels the field requires -- and, once the assigned user no longer qualifies, from then on without a write to the
     * form. Required, so a step never waits on nobody. It may not name the [fact], which holds for nobody then.
     */
    const val otherwise = "otherwise"

    /** The search keyword ([CTAK]) to set, whoever is assigned. Optional. */
    const val keyword = "keyword"

    /**
     * The client's fact that holds for anyone who could be named in the field -- active, and holding the labels it
     * requires as resolved for the form (`adjuster`, `region-northwest`) -- such as `isRegionAdjuster`: the **pool** a
     * step waits on while nobody is assigned, when the [otherwise] filter names it. Any filter may name it. Optional.
     */
    const val poolFact = "poolFact"

    /**
     * Whether a person in the step's pool may take it, naming themselves in the field, and its assignee give it back,
     * clearing it ([StepTakes], issue #1937): a team working from a shared pool rather than waiting to be assigned. Needs
     * a [poolFact], since the pool is who may take it, and a [valuePath] naming a field of the trait's own (no `.`).
     * Optional; false by default.
     */
    const val selfAssign = "selfAssign"

    /** The schema namespace and type names for this function's initialization data. */
    const val namespace = "kdr.wffncfu"
    const val initDataType = "CtaFilterByUser"
    const val otherwiseType = "CFUOtherwise"
}

/**
 * The `ctaFilter` function that assigns a step to a person (issue #1937): read a user field of the form (format
 * `gedra-user`), and while the user it names **qualifies** -- active, and holding every label the field requires
 * ([assigneeQualifies]) -- make the step wait on them: the [filter], in which the client's [fact] holds for that user
 * alone, stored with the user's id and those labels ([CtaAssignee]). A list of users assigns the first who qualifies.
 * With nobody named, or nobody who qualifies, [otherwise] decides, as it does for `ctaFilterByValue`; and since a user
 * disabled, or who lost a label, after the form was last written cannot have changed what was stored, the fallback is
 * stored beside the assignee and read in their place from then on ([passesCta]).
 *
 * The filter names a fact rather than the user, so a rule can still keep an override for someone else
 * (`isAssignedAdjuster|kdr:hasAdminLevel`) -- the gates admit whoever it admits. Waiting on you is narrower: an assigned
 * step waits on its assignee alone ([WaitingSteps]).
 *
 * With a [poolFact], the step also records who could be assigned it ([CtaPool]): anyone holding the field's labels as
 * resolved for this form, whatever the field holds. So an [otherwise] filter naming the fact waits on every adjuster of
 * the claim's region while nobody is assigned, from one rule rather than a case per region. With [selfAssign], anyone in
 * that pool may take the step while nobody is assigned it, and its assignee give it back ([StepTakes]).
 */
class CtaFilterByUserFn(
    override val priority: Int,
    /** The trait whose entry data is read. */
    val trait: String,
    /** The path into the trait entry's data to the field naming a user. */
    val valuePath: String,
    private val fact: String,
    private val assigned: CtaFilterChoice,
    private val otherwise: CtaFilterChoice,
    private val keyword: String?,
    private val poolFact: String?,
    /** Whether the step's pool may take it, and its assignee give it back ([CFU.selfAssign]). */
    val selfAssign: Boolean = false,
) : CtaFilterFn {
    override val fn: String = CFU.fn

    override val possibleFilters: List<String> = listOf(otherwise.filter)

    override val assignedFilters: List<String> = listOf(assigned.filter)

    override val readTraits: Set<String> = setOf(trait)

    override val mayLabel: Boolean = assigned.label != null || otherwise.label != null

    override val assigneeFacts: Set<String> = setOf(fact)

    override val poolFacts: Set<String> = setOfNotNull(poolFact)

    override fun computeCtaFilter(cxt: KdrCxt, params: CtaFilterParams) {
        keyword?.let { params.setKeyword(it) }
        val entry = params.entries.firstOrNull { it[GE.traitId].toOptStr() == trait }
        // One user, or a list of them, as the field at the path holds them, each with the labels the field requires.
        val union = GedraDataService.get(cxt).entryUnion(cxt, params.client, GedraDataType.formDoc)
        val dataType = traitDataTypeIn(union, trait)
        val uses = entry?.let { e -> dataType?.let { UserFields.collect(it, e[GE.data]) } }
            .orEmpty().filter { it.path.replace(listPosition, "") == valuePath }
        val pool = poolFact?.let { fact -> poolLabels(dataType, entry)?.let { CtaPool(fact, it, takes = selfAssign) } }
        // The first who qualifies is assigned: a user the field may still name, as a save asks of one newly named.
        val users = UserService.getOrNull(cxt)
        val use = uses.firstOrNull { use ->
            val user = use.userId?.let { users?.activeUserById(cxt, it) }
            val labels = use.labels
            user != null && labels != null && UserFieldUsers.mayBeNamed(user, params.client, labels)
        }
        val userId = use?.userId
        if (userId == null) {
            params.setFilter(otherwise.filter, otherwise.label, pool = pool)
        } else {
            val assignee = CtaAssignee(userId, fact, use.labels.orEmpty(), otherwise.filter, otherwise.label)
            params.setFilter(assigned.filter, assigned.label, assignee, pool)
        }
    }

    /**
     * The labels anyone in the pool holds: the field's, resolved against [entry]'s data -- or against none, without an
     * entry, so a label as written still makes a pool. Null when they cannot be worked out (the region not yet set), and
     * the pool is then nobody.
     */
    private fun poolLabels(dataType: SchType?, entry: Map<String, Any?>?): List<String>? {
        val at = dataType?.let { fieldAtPath(it, valuePath) } ?: return null
        val field = if (at.isUser()) at else at.itemType?.takeIf { it.isUser() } ?: return null
        return UserFieldLabels.resolve(field.userLabels, entry?.get(GE.data))
    }

    private companion object {
        /** A list position in a field's path (`reviewers[1]`), which the dotted [valuePath] does not have. */
        val listPosition = Regex("""\[\d+]""")
    }
}

/**
 * Builds a [CtaFilterByUserFn] from a usage's initialization data (issue #1937), validating it against
 * [initDataType] and throwing -- which the resolution pass turns into a config problem -- when it does not conform.
 * Registered in `CommonComponent` through `SchemaCollector.addWorkflowFunction`.
 */
object CtaFilterByUserCreation : WfFunctionCreation {
    override val fn: String = CFU.fn
    override val event: WfEventType = WfEventType.ctaFilter

    override fun create(cxt: KdrCxt, usage: WfFunctionUsage): WfFunction {
        val m = validatedInitData(initDataType(cxt), usage, CFU.fn)
        val fact = m[CFU.fact].toOptStr() ?: ""
        val poolFact = m[CFU.poolFact].toOptStr()
        // A core fact (`kdr:...`) means the same for every client and is never one person's, or one form's pool.
        for (named in listOfNotNull(fact, poolFact).filter { it.contains(':') }) {
            throw KdrException.mkConv("Function '${CFU.fn}' names the fact '$named', which is a core fact rather than the client's own.")
        }
        if (poolFact == fact) {
            throw KdrException.mkConv(
                "Function '${CFU.fn}' names '$fact' as both its fact and its pool's, which hold for different people.",
            )
        }
        val valuePath = m[CFU.valuePath].toOptStr() ?: ""
        val selfAssign = m[CFU.selfAssign] == true
        // Taking a step names the taker in the field, so who may take it is the pool, and the field is the trait's own.
        if (selfAssign && poolFact == null) {
            throw KdrException.mkConv(
                "Function '${CFU.fn}' sets ${CFU.selfAssign} with no ${CFU.poolFact}: the pool is who may take the step.",
            )
        }
        if (selfAssign && '.' in valuePath) {
            throw KdrException.mkConv(
                "Function '${CFU.fn}' sets ${CFU.selfAssign} on '$valuePath', inside another field: a step can be taken " +
                    "only through a field of the trait's own.",
            )
        }
        val otherwise = m[CFU.otherwise].toJsonMapOrEmpty()
        return CtaFilterByUserFn(
            priority = usage.priority,
            trait = m[CFU.trait].toOptStr() ?: "",
            valuePath = valuePath,
            fact = fact,
            assigned = CtaFilterChoice(null, m[CFU.filter].toOptStr() ?: fact, m[CFU.label].toOptStr()),
            otherwise = CtaFilterChoice(null, otherwise[CFU.filter].toOptStr() ?: "", otherwise[CFU.label].toOptStr()),
            keyword = m[CFU.keyword].toOptStr(),
            poolFact = poolFact,
            selfAssign = selfAssign,
        )
    }

    // The facts are the client's, so the client must declare them, as it declares what a userHasLabel function gives.
    override fun emittedCfacts(usage: WfFunctionUsage): Set<String> =
        setOfNotNull(usage.initData[CFU.fact].toOptStr(), usage.initData[CFU.poolFact].toOptStr())

    // Read off the usage as written: a keyword not on the list is refused when the usage is created, and lists nothing then.
    override fun searchKeywords(usage: WfFunctionUsage): Set<String> =
        setOfNotNull(usage.initData[CFU.keyword].toOptStr()?.takeIf { it in CTAK.all })

    // Parsed once and kept: the schema is a constant of the runtime, matching the other function kinds.
    private var parsed: SchType? = null

    override val initDataTypeName: String = "${CFU.namespace}.${CFU.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, CFU.namespace) {
        type(CFU.otherwiseType) {
            type = SCT.kObject
            description = "The CTA filter set when the field names nobody, or nobody active."
            property(CFU.filter, "The CTA filter: a cfact expression naming only facts about the person.", required = true)
            property(CFU.label, "The filter's label: a template saying who the CTA waits on.")
        }
        type(CFU.initDataType) {
            type = SCT.kObject
            description = "Make a task's CTA wait on the user a field of the form names, and optionally set its search keyword."
            property(WFD.fn, "The function discriminator; always '${CFU.fn}' here.", required = true) { const = CFU.fn }
            property(WFD.priority, "Run order within the task's ctaFilter list.") { type = SCT.integer }
            property(CFU.trait, "The trait whose entry data is read; any trait of the form.", required = true)
            property(CFU.valuePath, "A dotted path into the trait entry's data, to a field naming a user.", required = true)
            property(CFU.fact, "The client's fact holding for the assigned user alone, which the filter may name.", required = true)
            property(CFU.filter, "The CTA filter while a user is assigned; the fact alone by default.")
            property(CFU.label, "The filter's label: a template saying who the CTA waits on while a user is assigned.")
            property(CFU.otherwise, "The filter when the field names nobody active.", required = true) {
                ref(CFU.otherwiseType)
            }
            property(CFU.keyword, "The search keyword to set, whoever is assigned.") { CTAK.all.forEach { option(it) } }
            property(CFU.poolFact, "The client's fact holding for anyone who could be named in the field, which any filter may name.")
            property(CFU.selfAssign, "Whether anyone in the pool may take the step, and its assignee give it back; needs a poolFact.") {
                type = SCT.boolean
            }
        }
    }

    private fun initDataType(cxt: KdrCxt): SchType =
        parsed ?: parseSchemaTypes(initDataDefs(cxt)).getValue(initDataTypeName).also { parsed = it }
}

/**
 * Authors a [CFU.fn] usage's initialization data (issue #1937), used inside a `task(...) { function(ctaFilterByUser
 * { ... }) }` block. It emits the shape [CtaFilterByUserCreation] parses, so a code-built and a stored usage are alike.
 */
class CtaFilterByUserBuilder {
    /** The trait whose entry data is read. */
    var trait: String = ""

    /** A dotted path into the trait entry's data, to a user field. */
    var valuePath: String = ""

    /** The client's fact holding for the assigned user alone. */
    var fact: String = ""

    /** The CTA filter while a user is assigned; unset, the [fact] alone. */
    var filter: String? = null

    /** The filter's label; unset sets none. */
    var label: String? = null

    /** The search keyword ([CTAK]) to set, whoever is assigned; unset sets none. */
    var keyword: String? = null

    /** Run order within the task's ctaFilter list; unset leaves it at the default. */
    var priority: Int? = null

    /** The client's fact holding for anyone who could be named in the field ([CFU.poolFact]); unset, none. */
    var poolFact: String? = null

    /** Whether the pool may take the step, and its assignee give it back ([CFU.selfAssign]); false by default. */
    var selfAssign: Boolean = false

    private var otherwise: Map<String, Any?>? = null

    /** The filter (and its label) set when the field names nobody active. Required: see [CFU.otherwise]. */
    fun otherwise(filter: String, label: String? = null) {
        otherwise = buildMap { put(CFU.filter, filter); label?.let { put(CFU.label, it) } }
    }

    /** The usage's initialization data, ready for `function(...)`. */
    fun build(): Map<String, Any?> = buildMap {
        put(WFD.fn, CFU.fn)
        priority?.let { put(WFD.priority, it) }
        put(CFU.trait, trait)
        put(CFU.valuePath, valuePath)
        put(CFU.fact, fact)
        filter?.let { put(CFU.filter, it) }
        label?.let { put(CFU.label, it) }
        otherwise?.let { put(CFU.otherwise, it) }
        keyword?.let { put(CFU.keyword, it) }
        poolFact?.let { put(CFU.poolFact, it) }
        if (selfAssign) put(CFU.selfAssign, true)
    }
}

/** Builds [CFU.fn] initialization data with [CtaFilterByUserBuilder]; see it. */
fun ctaFilterByUser(build: CtaFilterByUserBuilder.() -> Unit): Map<String, Any?> = CtaFilterByUserBuilder().apply(build).build()
