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
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.schemaDefs
import com.dynamicruntime.common.user.UserFields
import com.dynamicruntime.common.util.toOptStr

/** The `userInField` function's name, its initialization-data fields, and its schema names (issue #1937). */
@Suppress("ConstPropertyName")
object UIF {
    /** The `fn` discriminator this function is declared under. */
    const val fn = "userInField"

    /** The trait whose entry data is read. Any trait of the form, not only one the task collects. */
    const val trait = "trait"

    /** A dotted path into the trait entry's data, to a field naming a user or a list of them (format `gedra-user`). */
    const val valuePath = "valuePath"

    /**
     * The client's fact that holds for every user the field names, and for nobody else: `isAssessor`. The client declares
     * it, and the task's rules may name it, most often negated (`~isAssessor`) to keep someone from approving their own
     * work.
     */
    const val fact = "fact"

    /** The schema namespace and type name for this function's initialization data. */
    const val namespace = "kdr.wffnuif"
    const val initDataType = "UserInField"
}

/**
 * The `ctaFilter` function that holds a client's [fact] for the users a field of the form names (issue #1937), on the
 * task while it is the call to action: `isAssessor` for everyone who saved a claim's assessment (a `g-writers` list), so
 * the approval can say `~isAssessor` and whoever assessed the claim cannot also approve it. It sets no filter of its
 * own. The fact is stored with the step ([CtaAssignment.named]) and held for those users wherever the step's rules are
 * judged -- the gate ([WorkflowTaskJudge]), a listing ([passesCta]), and Waiting on you ([WaitingSteps]) -- so each
 * agrees on who it excludes. Every user the field names counts, active or not, since the point is who did the work.
 */
class UserInFieldFn(
    override val priority: Int,
    /** The trait whose entry data is read. */
    val trait: String,
    /** The path into the trait entry's data to the field naming users. */
    val valuePath: String,
    private val fact: String,
) : CtaFilterFn {
    override val fn: String = UIF.fn

    override val possibleFilters: List<String> = emptyList()

    override val readTraits: Set<String> = setOf(trait)

    override val mayLabel: Boolean = false

    override val namedFacts: Set<String> = setOf(fact)

    override fun computeCtaFilter(cxt: KdrCxt, params: CtaFilterParams) {
        val entry = params.entries.firstOrNull { it[GE.traitId].toOptStr() == trait } ?: return
        val union = GedraDataService.get(cxt).entryUnion(cxt, params.client, GedraDataType.formDoc)
        val dataType = traitDataTypeIn(union, trait) ?: return
        val users = UserFields.collect(dataType, entry[GE.data])
            .filter { it.path.replace(listPosition, "") == valuePath }
            .mapNotNull { it.userId }
        if (users.isNotEmpty()) params.holdFor(fact, users)
    }

    private companion object {
        /** A list position in a field's path (`assessedBy[1]`), which the dotted [valuePath] does not have. */
        val listPosition = Regex("""\[\d+]""")
    }
}

/**
 * Builds a [UserInFieldFn] from a usage's initialization data (issue #1937), validating it against [initDataType] and
 * throwing -- which the resolution pass turns into a config problem -- when it does not conform. Registered in
 * `CommonComponent` through `SchemaCollector.addWorkflowFunction`.
 */
object UserInFieldCreation : WfFunctionCreation {
    override val fn: String = UIF.fn
    override val event: WfEventType = WfEventType.ctaFilter

    override fun create(cxt: KdrCxt, usage: WfFunctionUsage): WfFunction {
        val m = validatedInitData(initDataType(cxt), usage, UIF.fn)
        val fact = m[UIF.fact].toOptStr() ?: ""
        // A core fact (`kdr:...`) means the same for every client and is never held for the users one form names.
        if (fact.contains(':')) {
            throw KdrException.mkConv("Function '${UIF.fn}' names the fact '$fact', which is a core fact rather than the client's own.")
        }
        return UserInFieldFn(
            priority = usage.priority,
            trait = m[UIF.trait].toOptStr() ?: "",
            valuePath = m[UIF.valuePath].toOptStr() ?: "",
            fact = fact,
        )
    }

    // The fact is the client's, so the client must declare it, as it declares what a userHasLabel function gives.
    override fun emittedCfacts(usage: WfFunctionUsage): Set<String> = setOfNotNull(usage.initData[UIF.fact].toOptStr())

    // Parsed once and kept: the schema is a constant of the runtime, matching the other function kinds.
    private var parsed: SchType? = null

    override val initDataTypeName: String = "${UIF.namespace}.${UIF.initDataType}"

    override fun initDataDefs(cxt: KdrCxtBase): Map<String, Any?> = schemaDefs(cxt, UIF.namespace) {
        type(UIF.initDataType) {
            type = SCT.kObject
            description = "Hold a client's fact for every user a field of the form names, while the task is the call to action."
            property(WFD.fn, "The function discriminator; always '${UIF.fn}' here.", required = true) { const = UIF.fn }
            property(WFD.priority, "Run order within the task's ctaFilter list.") { type = SCT.integer }
            property(UIF.trait, "The trait whose entry data is read; any trait of the form.", required = true)
            property(UIF.valuePath, "A dotted path into the trait entry's data, to a field naming users.", required = true)
            property(UIF.fact, "The client's fact holding for every user the field names, which the task's rules may name.", required = true)
        }
    }

    private fun initDataType(cxt: KdrCxt): SchType =
        parsed ?: parseSchemaTypes(initDataDefs(cxt)).getValue(initDataTypeName).also { parsed = it }
}

/**
 * Authors a [UIF.fn] usage's initialization data (issue #1937), used inside a `task(...) { function(userInField { ... }) }`
 * block. It emits the shape [UserInFieldCreation] parses, so a code-built and a stored usage are alike.
 */
class UserInFieldBuilder {
    /** The trait whose entry data is read. */
    var trait: String = ""

    /** A dotted path into the trait entry's data, to a field naming users. */
    var valuePath: String = ""

    /** The client's fact holding for every user the field names. */
    var fact: String = ""

    /** Run order within the task's ctaFilter list; unset leaves it at the default. */
    var priority: Int? = null

    /** The usage's initialization data, ready for `function(...)`. */
    fun build(): Map<String, Any?> = buildMap {
        put(WFD.fn, UIF.fn)
        priority?.let { put(WFD.priority, it) }
        put(UIF.trait, trait)
        put(UIF.valuePath, valuePath)
        put(UIF.fact, fact)
    }
}

/** Builds [UIF.fn] initialization data with [UserInFieldBuilder]; see it. */
fun userInField(build: UserInFieldBuilder.() -> Unit): Map<String, Any?> = UserInFieldBuilder().apply(build).build()
