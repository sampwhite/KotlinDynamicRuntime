package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.cfact.analyzeCFactOrAlways
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfigCollector
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraGuardAnswer
import com.dynamicruntime.common.gedra.GedraGuardedWrite
import com.dynamicruntime.common.gedra.GedraTrait
import com.dynamicruntime.common.gedra.GedraWriteGrant
import com.dynamicruntime.common.gedra.GedraWriteGuard
import com.dynamicruntime.common.gedra.checkMode
import com.dynamicruntime.common.gedra.issue
import com.dynamicruntime.common.gedra.reportConfigProblem
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.AdminRules
import com.dynamicruntime.common.user.ReadScopeRules
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.joinAsPhrase
import com.dynamicruntime.common.util.toOptStr

/**
 * The traits' **read rules** (issue #2077): a trait with a [GedraTrait.readWhen] is given only to a caller the rule lets
 * in -- a reviewer's private notes, or a value tied to an approval before it is approved.
 *
 * **What a rule is judged against:** what a write rule sees ([TraitWriteRules]) -- the form's facts and those of the
 * workflows it is engaged with, as stored -- and the caller's own: the request's facts, the client's label facts, and
 * `kdr:isOwner`. A client's administrators always pass. A new form has no facts, and its maker is its owner.
 *
 * **Where it is held:** one step, [shown], before a form leaves the server -- the single read, a create's answer, a
 * workflow save's answer -- and the workflow view, which draws no task trait and shows no approval's trait it hides. What
 * the server reads for itself stays whole, so a task's status, an approval, and a guard judge the whole form. A caller it
 * does not let in may not write the trait either: [requireEdit] on an edit, [requireAtCreation] on a create and an
 * import. A write the server makes for itself (the system user's) is not a person's, and is not held to it.
 *
 * **A refusal says nothing of what is stored** (issue #2159). An edit is judged by the traits it names, before it is
 * compared with the form, so guessing a hidden value, deleting an entry that may not be there, and naming an entry's id are
 * all answered alike. For the same reason, whether a unique value is taken is told only of a trait the caller may read, and
 * which form holds it, and how it is written there, only when they may read the trait on that form too. A stored entry with
 * something wrong with it is told of only in the refusal of an edit of its own trait (issue #2164).
 *
 * **Over many forms** (issue #2078), a [Reader] judges each: the forms list shows its rows as [shown] would, before its
 * search, its sort, or its field-value suggestions read them, and names no step's assignee a hidden trait chose; a site's
 * forms (`SiteForms`) are read the same way; and a file read through a form must be linked there by a trait the caller
 * may read, unless they uploaded it or administer its client (`DataFileLinks.hiddenByLinks`).
 *
 * **Not covered here:** a fact worked out from a hidden trait, which another rule may show: avoiding that is the
 * configuration's author's. Nor a report, which only a client's administrators read.
 *
 * A rule that cannot be judged -- one that does not parse, or names a fact about a task -- hides the trait from everyone
 * but the client's administrators until it is fixed ([checkTraitReadRules] reports it).
 *
 * Theme: #RDRUL.
 */
object TraitReadRules {
    /** [client]'s traits with a read rule; most clients have none, which every check below answers first. */
    private fun ruled(cxt: KdrCxt, client: String): List<GedraTrait> =
        SchemaService.get(cxt).gedraTraitsFor(client).filter { it.readWhen != null }

    /**
     * The ids of [client]'s traits the caller may not read on a form owned by [ownerUserId] whose stored state [states]
     * gives; null [ownerUserId] for a new form, which the caller would own. [states] is asked for only when some trait has
     * a rule and the caller does not administer [client].
     */
    fun hidden(cxt: KdrCxt, client: String, ownerUserId: Long?, states: () -> List<Map<String, Any?>>): Set<String> =
        judgeFor(cxt, client)?.hidden(cxt, ownerUserId, states()) ?: emptySet()

    /** [row] as the caller may be given it: without the entries of a trait they may not read. [row] itself when none. */
    fun shown(cxt: KdrCxt, row: GedraDataRow): GedraDataRow = without(row, hiddenOn(cxt, row))

    /** The ids of the traits the caller may not read on [row], a form they may, judged on its state as it stands. */
    fun hiddenOn(cxt: KdrCxt, row: GedraDataRow): Set<String> =
        hidden(cxt, row.client, row.userId) { GedraDataService.get(cxt).readState(cxt, row.gedraId, ReadScopeRules.forCaller(cxt)) }

    /** [row] without the entries of [hidden]; [row] itself when [hidden] is empty. */
    private fun without(row: GedraDataRow, hidden: Set<String>): GedraDataRow =
        if (hidden.isEmpty()) row else row.withEntries(row.entries.filterNot { it[GE.traitId].toOptStr() in hidden })

    /**
     * What judges [client]'s read rules for the caller: null when it has none, or when the caller administers it, so
     * nothing is hidden. What does not change from form to form -- the rules, the facts they may name, and the caller's
     * own facts -- is worked out once here.
     */
    private fun judgeFor(cxt: KdrCxt, client: String): Judge? {
        val ruled = ruled(cxt, client)
        if (ruled.isEmpty() || AdminRules.oversees(cxt, client)) return null
        val registry = SchemaService.get(cxt).cfactsFor(client)
        return Judge(ruled, registry.names, unseenAt(cxt, client), registry.assemble(cxt))
    }

    /** [ruled] traits of one client, judged with the caller's own [callerFacts]: see [judgeFor]. */
    private class Judge(
        val ruled: List<GedraTrait>,
        val names: Set<String>,
        val unseen: Set<String>,
        val callerFacts: Set<String>,
    ) {
        /**
         * The ids of the [ruled] traits the caller may not read on a form owned by [ownerUserId] with [states]. The owner's
         * identity, when `kdr:isOwner` needs it, is [ownerIdentity]'s, or read for itself when that is null.
         */
        fun hidden(cxt: KdrCxt, ownerUserId: Long?, states: List<Map<String, Any?>>, ownerIdentity: (() -> String?)? = null): Set<String> {
            val facts = buildSet {
                addAll(TraitWriteRules.factsOf(states))
                addAll(callerFacts)
                addAll(if (ownerIdentity == null) RowCfacts.of(cxt, ownerUserId) else RowCfacts.of(cxt, ownerUserId, ownerIdentity))
            }
            return ruled.filterNot { holds(it.readWhen, names, unseen, facts) }.mapTo(HashSet()) { it.traitId }
        }
    }

    /** Whether some trait of [client] has a read rule the caller is held to: false for most clients, and for its administrators. */
    fun holdsCaller(cxt: KdrCxt, client: String): Boolean = ruled(cxt, client).isNotEmpty() && !AdminRules.oversees(cxt, client)

    /**
     * The read rules judged over many forms for one caller (issue #2078): a listing, with its search, sort, and
     * suggestions, and the forms a file is read through. Each client's rules are worked out once ([judgeFor]). A form's
     * state, and its owner's identity, are read only when its client has a rule the caller is held to, and [shownAll]
     * reads them for a whole set of forms in one batch each. [scope] is the caller's read scope, which admitted the forms.
     */
    class Reader(private val cxt: KdrCxt, private val scope: ReadScope = ReadScopeRules.forCaller(cxt)) {
        private val judges = HashMap<String, Judge?>()
        private val hiddenByForm = HashMap<String, Set<String>>()
        private val states = HashMap<String, List<Map<String, Any?>>>()
        private val identities = HashMap<Long, String?>()

        private fun judgeOf(client: String): Judge? = judges.getOrPut(client) { judgeFor(cxt, client) }

        /**
         * Reads, in one batch each, what judging [rows] needs: the state of each form whose client has a rule the caller is
         * held to, and the identities of their owners when `kdr:isOwner` would ask (off a test instance, for forms the
         * caller does not own). Nothing for most listings, whose clients have no read rule.
         */
        fun prepare(rows: Collection<GedraDataRow>) {
            val judged = rows.filter { judgeOf(it.client) != null && it.gedraId.fullId !in hiddenByForm && it.gedraId.fullId !in states }
            if (judged.isEmpty()) return
            states.putAll(GedraDataService.get(cxt).readStates(cxt, judged.map { it.gedraId }, scope))
            if (!RowCfacts.asksIdentity(cxt)) return
            val owners = judged.map { it.userId }.filter { it != cxt.userProfile.userId && it !in identities }.toSet()
            if (owners.isEmpty()) return
            val found = UserService.getOrNull(cxt)?.queryUsersByIds(cxt, owners, ReadScope.unrestricted).orEmpty()
            for (owner in owners) identities[owner] = found[owner]?.identityId
        }

        /** The ids of the traits the caller may not read on [row]. */
        fun hidden(row: GedraDataRow): Set<String> {
            val judge = judgeOf(row.client) ?: return emptySet()
            return hiddenByForm.getOrPut(row.gedraId.fullId) {
                val id = row.gedraId
                val formStates = states.remove(id.fullId)
                    ?: GedraDataService.get(cxt).readStates(cxt, listOf(id), scope)[id.fullId].orEmpty()
                val known = row.userId in identities
                judge.hidden(cxt, row.userId, formStates, if (known) ({ identities[row.userId] }) else null)
            }
        }

        /** [row] as the caller may be given it, as [TraitReadRules.shown] gives it. */
        fun shown(row: GedraDataRow): GedraDataRow = without(row, hidden(row))

        /** [rows] as the caller may be given them, read for them in one batch ([prepare]). */
        fun shownAll(rows: List<GedraDataRow>): List<GedraDataRow> {
            prepare(rows)
            return rows.map(::shown)
        }
    }

    /** The ids of [client]'s traits the caller may not read on a form they are making: what a creation view leaves out. */
    fun hiddenAtCreation(cxt: KdrCxt, client: String): Set<String> = hidden(cxt, client, null) { emptyList() }

    /** Refuses [entries] as those of a new form of [client] when the caller making it may not read one of their traits. */
    fun requireAtCreation(cxt: KdrCxt, client: String, entries: List<Map<String, Any?>>) {
        if (entries.isEmpty() || isServer(cxt)) return
        val traitIds = entries.mapNotNull { it[GE.traitId].toOptStr() }.toSet()
        refuse(cxt, client, hiddenAtCreation(cxt, client).filterTo(LinkedHashSet()) { it in traitIds })
    }

    /**
     * Refuses an edit of [row] that names one of [traitIds] the caller may not read, judged on the form's [states]. A patch
     * asks it of every trait it names, under the form's lock and before its edits are applied, so that the answer is the same
     * whatever the form holds: an edit that turns out to change nothing is refused too (issue #2159). A write the server
     * sanctions for one field ([grant], issue #1937), such as taking a step from a pool, is the server's.
     */
    fun requireEdit(
        cxt: KdrCxt,
        row: GedraDataRow,
        traitIds: Set<String>,
        grant: GedraWriteGrant?,
        states: () -> List<Map<String, Any?>>,
    ) {
        if (traitIds.isEmpty() || isServer(cxt) || grant?.covers(traitIds) == true) return
        val hidden = hidden(cxt, row.client, row.userId, states)
        refuse(cxt, row.client, traitIds.filterTo(LinkedHashSet()) { it in hidden })
    }

    /** Throws for a write to [hidden], traits of [client] the caller may not read; nothing for none. */
    fun refuse(cxt: KdrCxt, client: String, hidden: Set<String>) {
        if (hidden.isEmpty()) return
        val names = hidden.sorted().map { TraitLocks.traitName(cxt, client, it) }
        val them = if (names.size == 1) "it isn't" else "they aren't"
        throw KdrException("You can't change ${joinAsPhrase(names)}, since $them shown to you.", code = EXC.notAuthorized)
    }

    /** Whether [cxt] is the server acting for itself (the system user), which no read rule holds back. */
    internal fun isServer(cxt: KdrCxt): Boolean = cxt.userProfile.authId == null

    /** The facts a read rule of [client] may not name at run time: those its workflows' functions give a person on a task. */
    private fun unseenAt(cxt: KdrCxt, client: String): Set<String> {
        val workflows = WorkflowService.getOrNull(cxt)?.forClient(client)?.workflows?.values.orEmpty().map { it.def }
        return TraitWriteRules.personFacts(workflows, SchemaCollector.get(cxt)?.workflowFunctions.orEmpty())
    }

    /** Whether [rule] holds on [facts]: never, when it has a [problemOf]. */
    internal fun holds(rule: String?, names: Set<String>, unseen: Set<String>, facts: Set<String>): Boolean =
        problemOf(rule, names, unseen) == null && analyzeCFactOrAlways(rule, names, evaluateWith = facts).value == true

    /**
     * Whether [rule] can hold for the owner of a form: with `kdr:isOwner`, and some choice of the facts in [open] it names.
     * A rule naming more of them than anyone writes is taken to, rather than tried every way.
     */
    internal fun canHoldForOwner(rule: String, names: Set<String>, unseen: Set<String>, open: Set<String>): Boolean =
        canHoldForOwners(rule, names, unseen, open, emptySet())

    /**
     * Whether [rule] can hold for **every** owner of a form: with `kdr:isOwner`, for some choice of the form's facts in
     * [formOpen] it names, whatever choice of the caller's facts in [callerOpen] it names. A rule naming more of them than
     * anyone writes is taken to, rather than tried every way.
     */
    @Suppress("CollectionConcatenationToBuildCollection")
    internal fun canHoldForOwners(
        rule: String,
        names: Set<String>,
        unseen: Set<String>,
        formOpen: Set<String>,
        callerOpen: Set<String>,
    ): Boolean {
        val named = CFactParser.analyze(rule, names).names.filter { it !in RCF.all }
        val caller = named.filter { it in callerOpen }
        val form = named.filter { it in formOpen && it !in callerOpen }
        if (caller.size + form.size > 10) return true
        fun <T> subsets(of: List<T>) = (0 until (1 shl of.size)).asSequence().map { bits ->
            of.filterIndexedTo(HashSet()) { i, _ -> bits and (1 shl i) != 0 }
        }
        return subsets(form).any { f -> subsets(caller).all { p -> holds(rule, names, unseen, f + p + RCF.isOwner) } }
    }

    /**
     * Why [rule] does not parse against the client's fact [names], as the rest of a sentence about it, or null. What the
     * load reports of a rule itself; one naming a fact about a task, the rest of [problemOf], it reports as the cscope
     * check's ([CFactPlace.readWhen], issue #2088).
     */
    internal fun parseProblemOf(rule: String?, names: Set<String>): String? =
        rule?.let { analyzeCFactOrAlways(it, names).problems.firstOrNull() }?.let { "does not parse: ${it.message}" }

    /**
     * What is wrong with [rule], as the rest of a sentence about it, or null: it does not parse against the client's fact
     * [names], or it names a fact about a task -- one worked out as a task is shown, or one a task's function gives the
     * person looking ([unseen]). No read of a form is a task's, so such a name would read as absent.
     */
    internal fun problemOf(rule: String?, names: Set<String>, unseen: Set<String>): String? {
        if (rule == null) return null
        parseProblemOf(rule, names)?.let { return it }
        val named = CFactParser.analyze(rule, emptySet()).names.filter { it in unseen || it in TraitWriteRules.taskFacts }
        if (named.isEmpty()) return null
        return "names ${named.sorted()}, which is about a task or what a task's function says of the person looking. A read " +
            "rule sees the facts of the form, of the workflows it is in, and the caller's own."
    }
}

/**
 * Holds a recompute of a form's computed values to the traits whoever asked for it may read (issue #2077), as the write
 * guards hold it to a lock; see [TraitReadRules]. Of an edit it finds nothing more to refuse: the patch has already asked
 * [TraitReadRules.requireEdit] of every trait it names, changed or not.
 */
object TraitReadGuard : GedraWriteGuard {
    override fun check(cxt: KdrCxt, write: GedraGuardedWrite): GedraGuardAnswer? {
        if (!write.deletesGedra) TraitReadRules.requireEdit(cxt, write.row, write.changedTraits, write.grant) { write.states }
        return null
    }
}

/**
 * Checks the read rules of the traits [configs] declares (issue #2077), and the creation and core details workflows they
 * bear on:
 *
 * - **A rule that cannot be judged** ([TraitReadRules.problemOf]). The trait is kept; with a broken rule, only the client's
 *   administrators read it. A rule that does not parse is reported here; one naming a fact about a task, by the cscope
 *   check (`checkCScopes`, issue #2088), for which a read rule is a place like any other.
 * - **A trait other things than forms may carry**: only a form has facts for a rule to be judged by.
 * - **A trait creation requires that no owner of a new form may read**: a new form has no facts, and a maker who may not
 *   read a trait is not asked for it, so one nobody may read is required of nobody.
 * - **A trait core details requires that some owner may not read**, by the request's or a label's facts or by a fact the
 *   form gains only later: that owner could not complete the task, which is judged on the whole form.
 *
 * Run after the workflows are built, since a rule may not name a fact only their functions give a person.
 *
 * Theme: #RDRUL.
 */
@Suppress("CollectionConcatenationToBuildCollection")
fun checkTraitReadRules(
    cxt: KdrCxt,
    configs: GedraConfigCollector,
    creations: Collection<WfFunctionCreation>,
    issues: MutableList<GedraConfigIssue>,
    /** Check only this client's declarations, as a reload and a trial do; null checks them all. */
    onlyClient: String?,
    /** The workflows a client has, as just built. */
    registryOf: (client: String) -> WorkflowRegistry,
    cfactNamesOf: (client: String) -> Set<String>,
) {
    val requestNames = SchemaService.get(cxt).cfactsFor(GID.globalClient).requestNames
    val owners = configs.configs.map { it.gedraId.client }.distinct().filter { onlyClient == null || it == onlyClient }
    for (client in owners) {
        val visible = configs.traitsFor(client)
        if (visible.none { it.readWhen != null }) continue
        val names = cfactNamesOf(client)
        val registry = registryOf(client)
        val workflows = registry.workflows.values.map { it.def }
        val unseen = TraitWriteRules.personFacts(workflows, creations)
        for (bundle in configs.configs.filter { it.gedraId.client == client && it.checkMode(cxt) != BootCheckMode.off }) {
            // Only the declarations in force: one another stands over is nobody's rule.
            for (trait in bundle.traits.values.filter { t -> t.readWhen != null && visible.any { it === t } }) {
                val named = "Trait '${trait.traitId}' (config '${bundle.name}')"
                fun report(problem: String, degradedTo: String) =
                    reportConfigProblem(cxt, bundle.issue("$named $problem", degradedTo, GCEL.trait, trait.traitId), issues)
                // A fact about a task is the cscope check's to report (issue #2088): a read rule is one of its places.
                TraitReadRules.parseProblemOf(trait.readWhen, names)?.let {
                    report(
                        "has a ${CCT.readWhen} that $it",
                        "Keeping the trait; only the client's administrators may read it until the rule is fixed.",
                    )
                }
                if (trait.appliesTo.any { it != GedraDataType.formDoc }) {
                    report(
                        "has a ${CCT.readWhen}, and applies to ${trait.appliesTo.map { it.name }.sorted()}. A read rule is judged " +
                            "by a form's facts, so its trait may apply only to '${GedraDataType.formDoc.name}'.",
                        "Keeping the trait; on anything but a form, its rule is judged on no facts.",
                    )
                }
            }
        }
        // The rules that can be judged; one that cannot is reported already.
        val judged = visible.filter { it.readWhen != null && TraitReadRules.problemOf(it.readWhen, names, unseen) == null }
        if (judged.isEmpty()) continue
        // What a person may be, whoever they are: the request's facts, and the client's label facts.
        val callerNames = requestNames + labelFactNames(configs, client)
        val degradedTo = "Keeping the trait required; an owner it is hidden from cannot complete the task."
        registry.creation?.takeIf { it.bundle.checkMode(cxt) != BootCheckMode.off }?.let { creation ->
            for (trait in judged) {
                val rule = trait.readWhen ?: continue
                if (TraitReadRules.canHoldForOwner(rule, names, unseen, callerNames)) continue
                reportRequiredTrait(
                    cxt, configs, client, issues, creation, trait,
                    "but the trait's ${CCT.readWhen} ('$rule') hides it from the owner of a new form, whoever they are: a new " +
                        "form has no facts.",
                    degradedTo,
                )
            }
        }
        registry.coreDetails?.takeIf { it.bundle.checkMode(cxt) != BootCheckMode.off }?.let { core ->
            val later = TraitWriteRules.factsAfterCoreDetails(workflows, creations)
            for (trait in judged) {
                val rule = trait.readWhen ?: continue
                if (TraitReadRules.canHoldForOwners(rule, names, unseen, names - later - callerNames, callerNames)) continue
                reportRequiredTrait(
                    cxt, configs, client, issues, core, trait,
                    "but the trait's ${CCT.readWhen} ('$rule') hides it from some of the forms' owners, by who they are or " +
                        "until another workflow, or core details being complete, gives the form a fact. Core details are " +
                        "judged on the whole form, so such an owner could never complete them.",
                    degradedTo,
                )
            }
        }
    }
}
