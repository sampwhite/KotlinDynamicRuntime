package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WorkflowAudience
import com.dynamicruntime.common.gedra.workflow.WorkflowPhases
import com.dynamicruntime.common.gedra.workflow.WorkflowRegistry
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.appliesTo
import com.dynamicruntime.common.gedra.workflow.engagedWorkflowIds
import com.dynamicruntime.common.schema.SchFailCode
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.validate
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.AuthUserRow
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import kotlin.time.Instant
import com.dynamicruntime.common.schema.runWriteFunctions

/**
 * A **publish impact report** (issue #935): what publishing one of a client's stored configurations would do to the
 * data the client already stores.
 *
 * With a Shadow Sandbox, publishing is the promotion step -- there is no deploy, and the client runs the new revision
 * at once -- but the sandbox tries a change against its own data, not the client's. The trial (#843) says whether a
 * candidate configuration is valid; this says what it does to the rows already stored, which is what makes "publish
 * is the promotion" safe.
 *
 * ### What is judged
 *
 * The **candidate** is what the client would run after the publish: for a published-only client, its published
 * revisions with the named configuration's latest in place, built by the trial and kept by nothing. A client on
 * the latest tier already runs every latest revision, so publishing changes nothing it runs and its report is always
 * empty.
 *
 * Each of the client's live rows is judged twice -- under the configuration it runs now and under the candidate --
 * and only what the candidate breaks is reported ([ImpactKind]): a row that already has a problem is not the
 * publish's doing. Stored state is compared against the candidate's workflows rather than derived anew: a trial's
 * workflows carry no functions to run (see [TrialCandidate]), so a state the candidate would merely *derive
 * differently* is not reported, only one it no longer defines.
 *
 * ### Cost
 *
 * A scan of every row, synchronously, over the caches -- as a report run reads them. Past [scanLimitEnvVar] rows
 * nothing is read: the report says it is [ImpactReport.tooLarge] rather than answer for part of the rows, and a
 * publish then asks for acknowledgement as for any finding. A batch job (#867) is the way past the limit, once a
 * client that large needs one.
 */
@Suppress("ConstPropertyName")
object ConfigImpact {
    /** The most rows one report examines; past it the report examines none. */
    val scanLimitEnvVar = EnvVarDef(
        "KDR_IMPACT_SCAN_LIMIT", group = ENVGRP.gedra, defaultDoc = "50000",
        description = "The most stored rows a publish impact report examines (issue #935). The report runs in " +
            "memory over the caches, so a client with more rows than this gets a report saying it is too large, " +
            "which a publish asks to be acknowledged like any finding -- a report covering part of the rows would " +
            "pass a harmful change. The default is the report runs' (KDR_REPORT_SCAN_LIMIT).",
    )

    const val defaultScanLimit = 50_000

    /** How many rows are read from the data service at a time. */
    private const val readBatch = 500

    /**
     * The report for publishing [client]'s configurations [names] together (issue #1352), each as its latest revision
     * stands. Not found when the client has no such configuration.
     */
    fun report(cxt: KdrCxt, client: String, names: List<String>): ImpactReport {
        if (names.isEmpty()) throw KdrException.mkInput("An impact report must name at least one configuration.")
        val latest = names.distinct().map { name ->
            GedraConfigService.get(cxt).readLatest(cxt, GedraId.of(GedraConfigType.configDoc, client, name))
                ?: throw KdrException("No configuration '$name' for client '$client'.", code = EXC.notFound)
        }
        return reportFor(cxt, client, latest)
    }

    /**
     * The report for making [latest] -- revisions of [client]'s configurations, judged together (issue #1352) -- the
     * ones it runs. A publish asks on behalf of a published-only client alone, since a client on the latest tier
     * already runs [latest]. An editor's save that writes [latest] and makes it live in one step ([anyTier], issue
     * #1040) asks before the reload on either tier: what the client runs now is still the revisions before them.
     */
    fun reportFor(cxt: KdrCxt, client: String, latest: List<GedraConfigRow>, anyTier: Boolean = false): ImpactReport {
        val report = ImpactReport(client, latest.map { it.configId.baseId to it.version })
        val publishedOnly = GedraConfigService.get(cxt).publishedOnly(cxt, client)
        if (!publishedOnly && !anyTier) return report
        val data = GedraDataService.get(cxt)
        val idsByKind = GU.entryKinds.associateWith { data.liveGedraIds(cxt, it, client).sorted() }
        val limit = cxt.getEnvVar(scanLimitEnvVar)?.trim()?.toIntOrNull() ?: defaultScanLimit
        if (idsByKind.values.sumOf { it.size } > limit) return report.also { it.tooLarge = true }
        val candidate = GedraConfigTrial.candidate(cxt, client, latest, published = publishedOnly) ?: return report

        val now = Judged(SchemaService.get(cxt).storeFor(client).types, WorkflowService.get(cxt).forClient(client))
        val next = Judged(candidate.schema.types, candidate.workflows)
        val scope = ReadScope.ofClient(client)
        // The moment what is live is judged at: now, by the instance clock the workflows run on.
        val at = cxt.instanceNow()
        // The forms' write functions run as a write of them would: in their client, whose files they may read (#1883).
        val formsCxt = if (cxt.client == client) cxt else cxt.mkSubContext("impactForms", client)
        // The forms holding each value of a field the candidate makes unique (issue #1851), by kind, owner, and key.
        val holders = LinkedHashMap<Triple<String, Long, String>, MutableList<GedraDataRow>>()
        for ((kind, ids) in idsByKind) {
            for (batch in ids.chunked(readBatch)) {
                val rows = data.readGedras(cxt, kind, batch, scope)
                val states = if (kind == GedraDataType.formDoc) data.readStates(cxt, rows.values.map { it.gedraId }, scope) else emptyMap()
                for (id in batch) {
                    val row = rows[id] ?: continue
                    report.scanned++
                    judgeEntries(formsCxt, report, row, now.union(kind), next.union(kind))
                    collectNewlyUnique(row, now.union(kind), next.union(kind), holders)
                    judgeStates(cxt, report, row, states[id].orEmpty(), now.workflows, next.workflows, at)
                }
            }
        }
        for ((at, rows) in holders) {
            if (rows.size < 2) continue
            // A key over several fields (issue #2128) is named by its first, a field the form has, as a refusal shows it.
            val (traitId, field) = UniqueClaims.traitOfKind(at.first) to UniqueClaims.fieldOfKind(at.first).substringBefore(UNQ.keySep)
            rows.forEach { report.add(ImpactKind.valuesShared, it, traitId = traitId, field = field) }
        }
        return report
    }

    /** Adds to [holders] the values [row] holds in fields unique under [next] and not under [now]. */
    private fun collectNewlyUnique(
        row: GedraDataRow,
        now: SchType?,
        next: SchType?,
        holders: MutableMap<Triple<String, Long, String>, MutableList<GedraDataRow>>,
    ) {
        val was = UniqueClaims.slotsOf(now, row.entries).keys
        for (slot in UniqueClaims.slotsOf(next, row.entries).values) {
            if (slot.claimKind !in was) holders.getOrPut(Triple(slot.claimKind, row.userId, slot.key)) { mutableListOf() }.add(row)
        }
    }

    /**
     * Refuses a publish of [latest] (judged together) whose report finds anything (or could not be computed), with the report in the
     * refusal's `extraData` under [IMP.report] and its `errorCode` [IMP.refusedCode], so a caller can show it and ask
     * again with [IMP.acknowledgeImpact]. With [asSave] it is an editor's save made live at once (issue #1040): judged
     * on any tier ([reportFor]'s `anyTier`), and refused in a save's words.
     */
    fun requireNone(cxt: KdrCxt, client: String, latest: List<GedraConfigRow>, asSave: Boolean = false) {
        val report = reportFor(cxt, client, latest, anyTier = asSave)
        if (!report.blocks) return
        val (doing, again) = if (asSave) "This change" to "Save" else "Publishing ${report.describeConfigs()}" to "Publish"
        refuse(client, report, doing, again)
    }

    /**
     * Throws the refusal for [report], which blocks: what [doing] would do to [client]'s stored data -- the findings, or
     * that there were too many rows to examine -- and to do [again] acknowledging it, with the report in the refusal's
     * `extraData` under [IMP.report] and its `errorCode` [IMP.refusedCode].
     */
    private fun refuse(client: String, report: ImpactReport, doing: String, again: String): Nothing {
        val what = if (report.tooLarge) {
            "client '$client' stores more rows than an impact report examines (${scanLimitEnvVar.name}), so what it " +
                "would do to them is unknown"
        } else {
            report.findings.joinToString("; ") { it.describe() }
        }
        throw KdrException.mkInput(
            "$doing would affect data client '$client' already stores: $what. $again again acknowledging the impact " +
                "to go ahead.",
        ).also {
            it.extraData[KdrException.errorCodeKey] = IMP.refusedCode
            it.extraData[IMP.report] = report.toMap()
        }
    }

    /**
     * The report for changing [workflowId]'s parameters in [client] from [before] to [after], each as in force there
     * (issues #1121, #1356, #1384): each form [client] stores that is engaged with the workflow and that the change
     * would, at this moment, hide ([ImpactKind.workflowHidden]) or freeze ([ImpactKind.workflowFrozen]) -- its phase now
     * under each, so an end brought forward, a start pushed back, and turning it off are judged alike, by what they do now -- or
     * take out of its owner's sight ([ImpactKind.workflowUnseen]), as [WorkflowAudience] would judge the owner. The
     * forms judged are [client]'s own, a sandbox's its own.
     */
    fun paramsReport(cxt: KdrCxt, client: String, workflowId: String, before: WfParams, after: WfParams): ImpactReport {
        val report = ImpactReport(client, emptyList())
        val at = cxt.instanceNow()
        // The switch and the windows together (issue #1635): turning a workflow off hides it, as an ended lifetime does.
        val was = before.phaseAt(at)
        val will = after.phaseAt(at)
        val seenBefore = before.visibilityInForce
        val seenAfter = after.visibilityInForce
        val windowsHarm = (was.exists && !will.exists) || (was.calculates && !will.calculates)
        // Nothing the change could do to a form engaged with it: a phase no less shown, no less calculated, and nobody
        // who saw the workflow left out of it.
        if (!windowsHarm && (!seenAfter.restricted || seenBefore == seenAfter)) return report
        val data = GedraDataService.get(cxt)
        val ids = data.liveGedraIds(cxt, GedraDataType.formDoc, client).sorted()
        val limit = cxt.getEnvVar(scanLimitEnvVar)?.trim()?.toIntOrNull() ?: defaultScanLimit
        if (ids.size > limit) return report.also { it.tooLarge = true }
        val scope = ReadScope.ofClient(client)
        // Each owner looked up once, however many of their forms are engaged.
        val owners = HashMap<Long, AuthUserRow?>()
        fun owner(userId: Long) = owners.getOrPut(userId) { UserService.getOrNull(cxt)?.queryByUserId(cxt, userId) }
        for (batch in ids.chunked(readBatch)) {
            val rows = data.readGedras(cxt, GedraDataType.formDoc, batch, scope)
            val states = data.readStates(cxt, rows.values.map { it.gedraId }, scope)
            for (id in batch) {
                val row = rows[id] ?: continue
                report.scanned++
                if (workflowId !in engagedWorkflowIds(states[id].orEmpty())) continue
                when {
                    was.exists && !will.exists -> report.add(ImpactKind.workflowHidden, row, workflowId = workflowId)
                    was.calculates && !will.calculates -> report.add(ImpactKind.workflowFrozen, row, workflowId = workflowId)
                }
                if (seenAfter.restricted && seenBefore != seenAfter) {
                    val user = owner(row.userId)
                    if (WorkflowAudience.userSees(seenBefore, user, client) && !WorkflowAudience.userSees(seenAfter, user, client)) {
                        report.add(ImpactKind.workflowUnseen, row, workflowId = workflowId)
                    }
                }
            }
        }
        return report
    }

    /**
     * Refuses a change of [workflowId]'s parameters ([paramsReport]) that would hide, freeze, or take out of its owner's
     * sight a form engaged with it, with the report in the refusal as a publish's is, so the caller can show it and save
     * again acknowledging it.
     */
    fun requireNoneForParams(cxt: KdrCxt, client: String, workflowId: String, before: WfParams, after: WfParams) {
        val report = paramsReport(cxt, client, workflowId, before, after)
        if (report.blocks) refuse(client, report, "This change", "Save")
    }

    /** One configuration's view of a client: its entry unions and workflows. */
    private class Judged(val types: Map<String, SchType>, val workflows: WorkflowRegistry) {
        fun union(kind: GedraDataType): SchType? = types["${GCFG.globalNamespace}.${GU.unionName(kind)}"]
    }

    /**
     * A trait the candidate drops, an entry it no longer accepts that the running configuration did, and an entry whose
     * computed values its trait's `g-onWrite` functions would change (issue #1501).
     */
    private fun judgeEntries(cxt: KdrCxt, report: ImpactReport, row: GedraDataRow, now: SchType?, next: SchType?) {
        for (entry in row.entries) {
            val traitId = entry[GE.traitId].toOptStr() ?: continue
            val knownNow = now?.variants?.isKnown(traitId) == true
            val knownNext = next?.variants?.isKnown(traitId) == true
            if (knownNow && !knownNext) {
                report.add(ImpactKind.traitGone, row, traitId = traitId)
                continue
            }
            if (!knownNext) continue
            val failures = validate(next, entry)
            if (failures.isNotEmpty() && (now == null || !knownNow || validate(now, entry).isEmpty())) {
                // A trait newly supported counts too: its entries were never checked, and every edit now checks them. For
                // each field and failure (issue #1918), so forms that fail for different reasons are told apart.
                for ((field, code) in failures.map { fieldAnywhere(next.variants?.select(traitId), it.path) to it.code }.distinct()) {
                    report.add(ImpactKind.dataInvalid, row, traitId = traitId, field = field, code = code)
                }
            } else if (recomputes(cxt, entry, now?.variants?.select(traitId)?.takeIf { knownNow }, next.variants?.select(traitId))) {
                report.add(ImpactKind.valuesRecomputed, row, traitId = traitId)
            }
        }
    }

    /**
     * The field of an entry of [entryType] a failure at [path] is about (issue #1918), by the type and not by what the entry
     * holds, so a report has a finding for each field and not for each row: `lines[].amount` for `data.lines[3].amount`,
     * `extra.*` for a map's entry, and, for a key the type does not declare, the object that holds it. Empty for the data
     * as a whole.
     */
    internal fun fieldAnywhere(entryType: SchType?, path: String): String {
        val out = StringBuilder()
        var type = entryType
        for (step in pathStep.findAll(path)) {
            val name = step.groupValues[1]
            if (name.isEmpty()) {
                out.append("[]")
                type = type?.itemType
                continue
            }
            // A union's branch is the entry's own business: which one it is in is not known from here.
            val prop = type?.properties?.get(name)
            val shown = if (prop != null) name else if (type?.additionalValueType != null) "*" else break
            type = prop?.valueType ?: type.additionalValueType
            out.append(if (out.isEmpty()) shown else ".$shown")
        }
        return out.toString().removePrefix(GE.data).removePrefix(".")
    }

    private val pathStep = Regex("""([^.\[\]]+)|\[\d+]""")

    /**
     * Whether the `g-onWrite` functions of [next]'s data type would store other values for [entry] than the running
     * functions of [now]'s do (issue #1501) -- or than what is stored, for a trait the client does not run now. Judged
     * against the running functions rather than the stored values, so the report names what *publishing* changes: a
     * value already stale under the running functions is the recompute job's to settle, whatever is published.
     */
    private fun recomputes(cxt: KdrCxt, entry: Map<String, Any?>, now: SchType?, next: SchType?): Boolean {
        val schema = SchemaService.get(cxt)
        fun functionsOf(branch: SchType?) = branch?.properties?.get(GE.data)?.valueType?.let { schema.writeFunctionsFor(cxt, it) }.orEmpty()
        val nextFunctions = functionsOf(next)
        val nowFunctions = functionsOf(now)
        if (nextFunctions.isEmpty() && nowFunctions.isEmpty()) return false
        val data = entry[GE.data].toJsonMapOrEmpty()
        val running = if (now == null) data else runWriteFunctions(cxt, nowFunctions, data, data)
        // The next functions see what the running ones left as stored, so a value both stamp from the clock
        // (`stampWhen`, issue #2032) is the one stamp, not two a millisecond apart that would read as a change.
        return !entryDataUnchanged(entry + (GE.data to running), runWriteFunctions(cxt, nextFunctions, data, running))
    }

    /**
     * A workflow the candidate drops that the form takes part in, one it binds to form types the form is not of while the
     * form is engaged with it (issue #1905), and a recorded task it no longer defines. A
     * configuration change cannot move a workflow's time windows -- they are its parameters, not its definition (issue
     * #1356) -- so what a change of windows does is judged where they are saved ([paramsReport]).
     */
    private fun judgeStates(
        cxt: KdrCxt,
        report: ImpactReport,
        row: GedraDataRow,
        states: List<Map<String, Any?>>,
        now: WorkflowRegistry,
        next: WorkflowRegistry,
        at: Instant,
    ) {
        // Live now, as every endpoint finds a workflow ([WorkflowPhases.liveAt]). Deleting one already past its lifetime is
        // a safe delete -- deleted is how it passes it -- so only a workflow live now can be lost (issue #1354).
        fun liveNow(id: String): Boolean = WorkflowPhases.liveAt(cxt, now, id, at) != null
        val involved = LinkedHashSet<String>()
        row.creationWorkflowId?.workflowId?.let { involved.add(it) }
        involved.addAll(engagedWorkflowIds(states))
        states.filter { it[GE.traitId].toOptStr() == WFS.workflowState }
            .mapNotNullTo(involved) { it[GE.data].toJsonMapOrEmpty()[WFD.workflowId].toOptStr() }
        for (workflowId in involved) {
            if (liveNow(workflowId) && next.workflow(workflowId) == null) {
                report.add(ImpactKind.workflowGone, row, workflowId = workflowId)
            }
        }
        // An engaged workflow the candidate binds to form types this form is not of (issue #1905): the form keeps its
        // engagement, hidden, as one past its lifetime keeps it -- which the candidate does to it, so the report says so.
        val ftype = ftypeOf(row.entries)
        for (workflowId in engagedWorkflowIds(states)) {
            if (!liveNow(workflowId)) continue
            val before = now.workflow(workflowId)?.def ?: continue
            val after = next.workflow(workflowId)?.def ?: continue
            if (before.appliesTo(ftype) && !after.appliesTo(ftype)) {
                report.add(ImpactKind.workflowNotForType, row, workflowId = workflowId)
            }
        }
        for (state in states) {
            val data = state[GE.data].toJsonMapOrEmpty()
            val taskId = when (state[GE.traitId].toOptStr()) {
                WFS.workflowState -> data[WFS.ctaTask].toOptStr()
                WFS.workflowApproval -> data[WFS.taskId].toOptStr()
                else -> null
            } ?: continue
            val workflowId = data[WFD.workflowId].toOptStr() ?: continue
            if (!liveNow(workflowId)) continue
            val before = now.workflow(workflowId)?.def ?: continue
            val after = next.workflow(workflowId)?.def ?: continue
            if (taskId in before.tasksById && taskId !in after.tasksById) {
                report.add(ImpactKind.stateStranded, row, workflowId = workflowId, taskId = taskId)
            }
        }
    }
}

/**
 * Whether a publish checks its impact on stored data (issue #935): [unchecked] for a publish that cannot touch it --
 * an editor's copy or menu change, a definition's sandbox flag -- [refuse] to refuse one whose report finds anything,
 * [acknowledged] for a caller who has seen the report and goes ahead.
 */
@Suppress("EnumEntryName")
enum class ImpactGate { unchecked, refuse, acknowledged }

/** A publish impact report (issue #935); see [ConfigImpact]. The wire names are [IMP]'s. */
class ImpactReport(
    val client: String,
    /** The configurations judged together, each its name and the version of the revision judged (issue #1352). */
    val configs: List<Pair<String, Int>>,
) {
    var scanned = 0
    var tooLarge = false
    private val byKey = LinkedHashMap<List<String?>, ImpactFinding>()

    /** The findings, in the order first met. */
    val findings: List<ImpactFinding> get() = byKey.values.toList()

    /** The configurations as a refusal names them: "configuration 'main'", or "configurations 'a' and 'b'". */
    fun describeConfigs(): String {
        val quoted = configs.map { "'${it.first}'" }
        return if (quoted.size == 1) "configuration ${quoted[0]}" else "configurations ${quoted.dropLast(1).joinToString(", ")} and ${quoted.last()}"
    }

    /** Whether a publish needs acknowledging: something found, or nothing could be examined. */
    val blocks: Boolean get() = tooLarge || byKey.isNotEmpty()

    fun add(
        kind: ImpactKind,
        row: GedraDataRow,
        traitId: String? = null,
        workflowId: String? = null,
        taskId: String? = null,
        field: String? = null,
        code: SchFailCode? = null,
    ) {
        byKey.getOrPut(listOf(kind.name, traitId, workflowId, taskId, field, code?.name)) {
            ImpactFinding(kind, traitId, workflowId, taskId, field?.takeIf { it.isNotEmpty() }, code)
        }.rows.add(row.gedraId.fullId)
    }

    fun toMap(): Map<String, Any?> = linkedMapOf(
        IMP.client to client,
        IMP.configs to configs.map { (name, version) -> linkedMapOf(IMP.name to name, IMP.version to version) },
        IMP.scanned to scanned,
        IMP.tooLarge to tooLarge,
        IMP.findings to findings.map { it.toMap() },
    )
}

/** Rows one publish would affect the same way: a [kind] and what it is about. */
class ImpactFinding(
    val kind: ImpactKind,
    val traitId: String?,
    val workflowId: String?,
    val taskId: String?,
    /** The field of the trait's data it is about (issue #1918), by its name: its reader wants the schema's, not a label. */
    val field: String? = null,
    /** Why the field would no longer validate. */
    val code: SchFailCode? = null,
) {
    /** The rows affected, by gedra id; a row counts once however many of its entries are. */
    val rows: MutableSet<String> = LinkedHashSet()

    fun describe(): String {
        val what = when (kind) {
            ImpactKind.traitGone -> "trait '$traitId' would no longer be supported"
            ImpactKind.dataInvalid -> "${field?.let { "'$it' of trait '$traitId'" } ?: "entries of trait '$traitId'"} would no " +
                "longer validate${code?.let { " (${it.name})" }.orEmpty()}"
            ImpactKind.valuesShared ->
                "values of '$field' of trait '$traitId', which would have to be unique, are shared by forms of one owner"
            ImpactKind.workflowGone -> "workflow '$workflowId' would no longer exist"
            ImpactKind.stateStranded -> "workflow '$workflowId' would no longer define task '$taskId'"
            ImpactKind.workflowFrozen -> "workflow '$workflowId' would stop being tracked now, freezing what it shows"
            ImpactKind.workflowHidden -> "workflow '$workflowId' would be outside its lifetime now, and not shown"
            ImpactKind.workflowUnseen -> "workflow '$workflowId' would no longer be seen by the form's owner"
            ImpactKind.workflowNotForType -> "workflow '$workflowId' would no longer be for the form's type, and not shown"
            ImpactKind.valuesRecomputed -> "values computed for trait '$traitId' would change at the form's next write"
        }
        return "${rows.size} row(s), $what"
    }

    fun toMap(): Map<String, Any?> = buildMap {
        put(IMP.kind, kind.name)
        traitId?.let { put(IMP.traitId, it) }
        workflowId?.let { put(IMP.workflowId, it) }
        taskId?.let { put(IMP.taskId, it) }
        field?.let { put(IMP.field, it) }
        code?.let { put(IMP.code, it.name) }
        put(IMP.count, rows.size)
        put(IMP.sampleIds, rows.take(IMP.sampleLimit))
    }
}
