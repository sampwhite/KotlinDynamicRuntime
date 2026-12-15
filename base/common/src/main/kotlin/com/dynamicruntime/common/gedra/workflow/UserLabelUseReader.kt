package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactEffect
import com.dynamicruntime.common.cfact.CFactRegistry
import com.dynamicruntime.common.cfact.effectOf
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.gedra.ClientWorkflowEdit
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.formTraitName
import com.dynamicruntime.common.gedra.traitDataTypeIn
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.uiblock.UiBlockService
import com.dynamicruntime.common.uiblock.collectExpressions
import com.dynamicruntime.common.user.UserFieldLabels
import com.dynamicruntime.common.user.UserLabelUse
import com.dynamicruntime.common.user.UserLabelUseKind
import com.dynamicruntime.common.user.fieldAtPath
import com.dynamicruntime.common.user.joinedWithAnd
import com.dynamicruntime.common.user.joinedWithOr
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * What a client's configuration does with each user label (issue #1658), worked out on read from what the client runs --
 * so the Users editor can say why a person might need a label, and never states a meaning the configuration does not give
 * it.
 *
 * A label means something in these places:
 *  - **A fact a holder has**, judged by what a rule does with it: one a task's `userHasLabel` function ([ULH]) emits, on
 *    that task, and each of the client's own facts that names the label (`CFactDef.userLabel`, issue #2082), in any rule
 *    about the caller. In a task's rules it lets a holder approve ([UserLabelUseKind.approves]) or save
 *    ([UserLabelUseKind.saves]), or keeps them from it ([UserLabelUseKind.blocks]); otherwise it only changes what the task
 *    shows ([UserLabelUseKind.tests]). The client's own is also looked for in a lock's `overrideWhen`
 *    ([UserLabelUseKind.overrides]), a form type's `setWhen` ([UserLabelUseKind.setsType]), a trait's `readWhen`
 *    ([UserLabelUseKind.reads]), and a menu entry's condition ([UserLabelUseKind.menu]), and is listed itself
 *    ([UserLabelUseKind.gives]), since it can be tested elsewhere too.
 *  - **A task's `ctaFilterByUser` function** ([CFU], issue #1937): the labels the user field it reads requires, whom
 *    the task may be assigned to ([UserLabelUseKind.assigned]). A templated label (`region-${region}`) is each label it
 *    can come to, over the closed choices of the fields it reads, with the choices it is required under as the use's
 *    condition; one reading a field with no closed choices names no label anybody could be told to hold, and is left out.
 *  - **A restricted workflow's visibility** naming the label ([UserLabelUseKind.sees]).
 *
 * A rule is judged, not searched for the fact's name ([effectOf]): one a fact keeps from holding (`~isReviewer`) lets a
 * holder do nothing, one somebody with no label can meet as well is said to have other ways ([UserLabelUse.otherWays]), and
 * one another label can meet instead names that label ([UserLabelUse.otherLabels]).
 *
 * A workflow turned off (issue #1635) is skipped: while off it asks nothing of anybody.
 */
object UserLabelUseReader {
    /**
     * Each label [client]'s configuration uses, to its uses: its workflows', in workflow and task order, then those of its
     * form types, traits, and menu, and the client's own facts it gives. A label nothing uses is absent.
     */
    fun usesByLabel(cxt: KdrCxt, client: String): Map<String, List<UserLabelUse>> {
        val params = WorkflowParamsService.get(cxt)
        val cfacts = SchemaService.get(cxt).cfactsFor(client)
        val labelFacts = factsByLabel(cfacts)
        val out = linkedMapOf<String, MutableList<UserLabelUse>>()
        fun add(label: String, use: UserLabelUse) {
            out.getOrPut(label) { mutableListOf() }.add(use)
        }
        // The client's traits, for the user fields its ctaFilterByUser functions read; asked once, and only if one does.
        val union by lazy { GedraDataService.get(cxt).entryUnion(cxt, client, GedraDataType.formDoc) }
        for (declared in WorkflowService.get(cxt).forClient(client).workflows.values) {
            val def = declared.def
            val resolved = params.resolve(cxt, client, def.workflowId)
            if (resolved.inForce.enabled == false) continue
            // The labels as the client's page shows them, fragment pulls resolved; as written when none pulls any.
            val shown = ClientWorkflowEdit.shownLabels(cxt, client, def)
            val workflowLabel = shown?.get(WFD.label).toOptStr() ?: def.label.ifEmpty { def.workflowId }
            val taskLabels = shown?.get(WFD.tasks).toJsonMapOrEmpty()
            for (task in def.tasks) {
                val taskLabel = taskLabels[task.id].toOptStr() ?: task.label.ifEmpty { null }
                fun use(label: String, kind: UserLabelUseKind, met: Met? = null, condition: String? = null) = add(
                    label,
                    UserLabelUse(
                        kind, def.workflowId, workflowLabel, task.id, taskLabel, met?.cfact, condition,
                        otherWays = met?.otherWays ?: false, otherLabels = met?.otherLabels.orEmpty(),
                    ),
                )
                // Only a function that resolved: one dropped as a config problem asks nothing of anybody.
                val resolvedFns = task.resolvedFunctions.mapTo(HashSet()) { it.fn }
                val usages = task.functionUsages.filter { it.fn in resolvedFns }
                val emitted = linkedMapOf<String, MutableSet<String>>()
                for (usage in usages.filter { it.fn == ULH.fn }) {
                    val label = usage.initData[ULH.label].toOptStr() ?: continue
                    val cfact = usage.initData[ULH.cfact].toOptStr() ?: continue
                    emitted.getOrPut(label) { linkedSetOf() }.add(cfact)
                }
                // A label's facts are judged together, since a holder has them all: a rule either of two could meet still
                // needs the label.
                val onTask = (emitted.keys + labelFacts.keys).associateWith { emitted[it].orEmpty() + labelFacts[it].orEmpty() }
                for (label in onTask.keys) {
                    val found = taskUses(task, label, onTask, cfacts)
                    found.forEach { (kind, met) -> use(label, kind, met) }
                    // A function's fact is worked out for this task, so it is the task's to say even when no rule names it.
                    if (found.isEmpty()) emitted[label]?.let { use(label, UserLabelUseKind.tests, Met(it.first())) }
                }
                for (usage in usages.filter { it.fn == CFU.fn }) {
                    val trait = usage.initData[CFU.trait].toOptStr() ?: continue
                    val valuePath = usage.initData[CFU.valuePath].toOptStr() ?: continue
                    val data = traitDataTypeIn(union, trait) ?: continue
                    for ((label, condition) in assignedLabels(data, valuePath)) {
                        use(label, UserLabelUseKind.assigned, condition = condition)
                    }
                }
            }
            for (label in labelFacts.keys) {
                for (lock in def.locks) {
                    val met = helped(lock.overrideWhen, label, labelFacts, cfacts) ?: continue
                    add(
                        label,
                        UserLabelUse(
                            UserLabelUseKind.overrides, def.workflowId, workflowLabel, cfact = met.cfact,
                            subject = formTraitName(cxt, client, lock.traitId), otherWays = met.otherWays,
                            otherLabels = met.otherLabels,
                        ),
                    )
                }
            }
            val visibility = resolved.visibility
            if (visibility.mode == WfVisibilityMode.restricted) {
                for (label in visibility.labels) add(label, UserLabelUse(UserLabelUseKind.sees, def.workflowId, workflowLabel))
            }
        }
        for (label in labelFacts.keys) clientUses(cxt, client, label, labelFacts, cfacts).forEach { add(label, it) }
        return out
    }

    /** The client's own facts each label gives (issue #2082), as [cfacts] declares them. */
    private fun factsByLabel(cfacts: CFactRegistry): Map<String, Set<String>> =
        cfacts.defs.values.filter { it.userLabel != null }.groupBy({ it.userLabel!! }, { it.name }).mapValues { it.value.toSet() }

    /** What [client]'s configuration outside its workflows does with [label]'s facts in [labelFacts], and the facts themselves. */
    private fun clientUses(
        cxt: KdrCxt, client: String, label: String, labelFacts: Map<String, Set<String>>, cfacts: CFactRegistry,
    ): List<UserLabelUse> = buildList {
        fun use(kind: UserLabelUseKind, rule: String?, subject: () -> String) {
            val met = helped(rule, label, labelFacts, cfacts) ?: return
            add(UserLabelUse(kind, cfact = met.cfact, subject = subject(), otherWays = met.otherWays, otherLabels = met.otherLabels))
        }
        for (type in FTypeService.getOrNull(cxt)?.forClient(client)?.values.orEmpty()) {
            use(UserLabelUseKind.setsType, type.setWhen) { type.label }
        }
        val def = ClientService.get(cxt).present(client)
        for (trait in def?.let { SchemaService.get(cxt).supportedGedraTraitsFor(client, it) }.orEmpty()) {
            use(UserLabelUseKind.reads, trait.readWhen) { formTraitName(cxt, client, trait.traitId) }
        }
        val menu = UiBlockService.get(cxt).merged(cxt, HMENU.block, client).content[HFLD.menu].toJsonListOfMaps()
        for (item in menu) {
            use(UserLabelUseKind.menu, item[UIB.cfactExpression].toOptStr()) {
                item[HFLD.label].toOptStr() ?: item[HFLD.id].toOptStr() ?: ""
            }
        }
        labelFacts[label].orEmpty().forEach { add(UserLabelUse(UserLabelUseKind.gives, cfact = it)) }
    }

    /**
     * The labels the user field at [valuePath] of [data] (a trait's data) requires, each to the condition under which it
     * does -- "Region is Southwest", by the fields' titles and the choices' labels -- or to null for one required whatever
     * the form holds. A templated label reading a field with no closed choices is left out: nothing says what it comes to.
     */
    fun assignedLabels(data: SchType, valuePath: String): Map<String, String?> {
        val at = fieldAtPath(data, valuePath) ?: return emptyMap()
        val labels = (if (at.isUser()) at else at.itemType?.takeIf { it.isUser() })?.userLabels.orEmpty()
        val read = UserFieldLabels.paths(labels).associateWith { fieldAtPath(data, it) }
        val choices = read.mapNotNull { (path, field) ->
            field?.options?.takeIf { !field.openOptions }?.let { options -> path to options.map { it.value } }
        }.toMap()
        val byLabel = UserFieldLabels.expandByLabel(labels, choices)
            ?: return labels.filterNot(UserFieldLabels::isTemplate).associateWith { null }
        fun worded(path: String, value: String): String {
            val field = read[path]
            val name = field?.title ?: humanizeFieldName(path.substringAfterLast('.'))
            return "$name is ${field?.options?.firstOrNull { it.value == value }?.label ?: value}"
        }
        return byLabel.mapValues { (_, under) ->
            under.takeIf { it.isNotEmpty() }?.map { combination ->
                joinedWithAnd(combination.entries.map { (path, value) -> worded(path, value) })
            }?.let(::joinedWithOr)
        }
    }

    /**
     * A rule or a display that tests a label's facts: the first of them it names, and for one they help meet, whether
     * somebody with no label can meet it too, and the other labels that can help meet it instead.
     */
    private class Met(val cfact: String, val otherWays: Boolean = false, val otherLabels: List<String> = emptyList()) {
        /** Whether nothing but the label will do. */
        val needed: Boolean get() = !otherWays && otherLabels.isEmpty()
    }

    /** What having [label] does to [rule], by the facts each label gives where it is tested ([labelFacts]); none for no rule. */
    private fun effectOn(rule: String?, label: String, labelFacts: Map<String, Set<String>>, cfacts: CFactRegistry): CFactEffect =
        // A rule that does not parse is met by nobody, and the load has reported it.
        rule?.let { cfacts.analyze(it).predicate }?.effectOf(label, labelFacts) ?: CFactEffect.none

    /** The first fact of [label]'s that [rule] names, or null. */
    private fun named(rule: String, label: String, labelFacts: Map<String, Set<String>>, cfacts: CFactRegistry): String? =
        cfacts.analyze(rule).names.firstOrNull { it in labelFacts[label].orEmpty() }

    /** How having [label] helps meet [rule], or null when it does not; see [effectOn]. */
    private fun helped(rule: String?, label: String, labelFacts: Map<String, Set<String>>, cfacts: CFactRegistry): Met? {
        val effect = effectOn(rule, label, labelFacts, cfacts)
        if (rule == null || !effect.helps) return null
        return named(rule, label, labelFacts, cfacts)?.let { Met(it, effect.otherWays, effect.otherGivers) }
    }

    /**
     * What [task] does with having [label], by the facts each label gives on it ([onTask]): lets a holder approve when they
     * help meet the approval's rule -- any of its steps' rules, issue #1702; the default rule names `kdr:reviewer` -- and
     * save when they help meet the rule for who may save (a task has one or the other); keeps a holder from it when a rule
     * they do not help holds against them, as one step of an approval may while another needs them; and failing all of
     * these, changes what the task shows, when a rule or a display of it names one. Empty when nothing of it names any.
     */
    private fun taskUses(
        task: WfTask, label: String, onTask: Map<String, Set<String>>, cfacts: CFactRegistry,
    ): List<Pair<UserLabelUseKind, Met>> {
        val approveWhens = task.approval?.approveWhens.orEmpty()
        val rules = buildList {
            addAll(approveWhens)
            addAll(listOfNotNull(task.saveWhen))
        }
        val found = buildList {
            approving(approveWhens.mapNotNull { helped(it, label, onTask, cfacts) })?.let { add(UserLabelUseKind.approves to it) }
            helped(task.saveWhen, label, onTask, cfacts)?.let { add(UserLabelUseKind.saves to it) }
            rules.firstOrNull { rule -> effectOn(rule, label, onTask, cfacts).let { it.hinders && !it.helps } }
                ?.let { named(it, label, onTask, cfacts) }?.let { add(UserLabelUseKind.blocks to Met(it)) }
        }
        if (found.isNotEmpty()) return found
        val shown = rules + task.display?.let(::collectExpressions).orEmpty()
        return listOfNotNull(
            shown.firstNotNullOfOrNull { named(it, label, onTask, cfacts) }?.let { UserLabelUseKind.tests to Met(it) },
        )
    }

    /**
     * An approval's use, from its steps' rules the label helps meet ([steps]); null when it helps with none. A step
     * somebody with no label cannot give holds the approval up, so the approval has other ways only when every one of them
     * does, and needs the label when one of them does. Otherwise the labels that could give some held-up step are named.
     */
    private fun approving(steps: List<Met>): Met? {
        val heldUp = steps.filterNot { it.otherWays }
        return heldUp.firstOrNull { it.needed }
            ?: heldUp.firstOrNull()?.let { Met(it.cfact, otherLabels = heldUp.flatMap { step -> step.otherLabels }.distinct()) }
            ?: steps.firstOrNull()
    }
}
