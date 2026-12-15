package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactRegistry
import com.dynamicruntime.common.cfact.effectOf
import com.dynamicruntime.common.cfact.referencedNames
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
 *    ([UserLabelUseKind.saves]), or only changes what the task shows ([UserLabelUseKind.tests]). The client's own is also
 *    looked for in a lock's `overrideWhen` ([UserLabelUseKind.overrides]), a form type's `setWhen`
 *    ([UserLabelUseKind.setsType]), a trait's `readWhen` ([UserLabelUseKind.reads]), and a menu entry's condition
 *    ([UserLabelUseKind.menu]), and is listed itself ([UserLabelUseKind.gives]), since it can be tested elsewhere too.
 *  - **A task's `ctaFilterByUser` function** ([CFU], issue #1937): the labels the user field it reads requires, whom
 *    the task may be assigned to ([UserLabelUseKind.assigned]). A templated label (`region-${region}`) is each label it
 *    can come to, over the closed choices of the fields it reads, with the choices it is required under as the use's
 *    condition; one reading a field with no closed choices names no label anybody could be told to hold, and is left out.
 *  - **A restricted workflow's visibility** naming the label ([UserLabelUseKind.sees]).
 *
 * A rule is judged, not searched for the fact's name ([effectOf]): one a fact keeps from holding (`~isReviewer`) lets a
 * holder do nothing, and one another fact can meet as well is said to have other ways ([UserLabelUse.otherWays]).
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
                fun use(
                    label: String, kind: UserLabelUseKind, cfact: String? = null, condition: String? = null, otherWays: Boolean = false,
                ) = add(
                    label,
                    UserLabelUse(kind, def.workflowId, workflowLabel, task.id, taskLabel, cfact, condition, otherWays = otherWays),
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
                for (label in emitted.keys + labelFacts.keys) {
                    val onTask = emitted[label].orEmpty()
                    val found = taskUse(task, onTask + labelFacts[label].orEmpty(), cfacts)
                    when {
                        found != null -> use(label, found.kind, cfact = found.cfact, otherWays = found.otherWays)
                        // A function's fact is worked out for this task, so it is the task's to say even when no rule names it.
                        onTask.isNotEmpty() -> use(label, UserLabelUseKind.tests, cfact = onTask.first())
                    }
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
            for ((label, facts) in labelFacts) {
                for (lock in def.locks) {
                    val met = helped(lock.overrideWhen, facts, cfacts) ?: continue
                    add(
                        label,
                        UserLabelUse(
                            UserLabelUseKind.overrides, def.workflowId, workflowLabel, cfact = met.cfact,
                            subject = formTraitName(cxt, client, lock.traitId), otherWays = met.otherWays,
                        ),
                    )
                }
            }
            val visibility = resolved.visibility
            if (visibility.mode == WfVisibilityMode.restricted) {
                for (label in visibility.labels) add(label, UserLabelUse(UserLabelUseKind.sees, def.workflowId, workflowLabel))
            }
        }
        for ((label, facts) in labelFacts) clientUses(cxt, client, facts, cfacts).forEach { add(label, it) }
        return out
    }

    /** The client's own facts each label gives (issue #2082), as [cfacts] declares them. */
    private fun factsByLabel(cfacts: CFactRegistry): Map<String, Set<String>> =
        cfacts.defs.values.filter { it.userLabel != null }.groupBy({ it.userLabel!! }, { it.name }).mapValues { it.value.toSet() }

    /** What [client]'s configuration outside its workflows does with [facts], those one label gives, and the facts themselves. */
    private fun clientUses(cxt: KdrCxt, client: String, facts: Set<String>, cfacts: CFactRegistry): List<UserLabelUse> = buildList {
        fun use(kind: UserLabelUseKind, rule: String?, subject: () -> String) {
            val met = helped(rule, facts, cfacts) ?: return
            add(UserLabelUse(kind, cfact = met.cfact, subject = subject(), otherWays = met.otherWays))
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
        facts.forEach { add(UserLabelUse(UserLabelUseKind.gives, cfact = it)) }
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

    /** What a rule or a task makes of a label's facts: the kind of use, the fact it names, and whether it has other ways. */
    private class FactUse(val kind: UserLabelUseKind, val cfact: String, val otherWays: Boolean)

    /** A rule some of a label's facts help meet: the first of them it names, and whether it can be met without any. */
    private class Met(val cfact: String, val otherWays: Boolean)

    /** How [facts], those a holder of one label has, help meet [rule], or null when they do not. */
    private fun helped(rule: String?, facts: Set<String>, cfacts: CFactRegistry): Met? {
        // A rule that does not parse is met by nobody, and the load has reported it.
        val predicate = rule?.let { cfacts.analyze(it).predicate } ?: return null
        val effect = predicate.effectOf(facts)
        return if (effect.helps) Met(predicate.referencedNames().first { it in facts }, otherWays = !effect.needed) else null
    }

    /**
     * What [task] does with [facts], those a holder of one label has on it: lets a holder approve when they help meet the
     * approval's rule -- any of its steps' rules, issue #1702; the default rule names `kdr:reviewer` -- or save when they
     * help meet the rule for who may save, and otherwise only changes what the task shows, when a rule or a display of it
     * names one. Null when nothing of it names any.
     *
     * An approval has other ways only when every step's rule the facts help with does: a step that needs the label holds
     * the approval up without it.
     */
    private fun taskUse(task: WfTask, facts: Set<String>, cfacts: CFactRegistry): FactUse? {
        val approveWhens = task.approval?.approveWhens.orEmpty()
        val approving = approveWhens.mapNotNull { helped(it, facts, cfacts) }
        if (approving.isNotEmpty()) {
            val needed = approving.firstOrNull { !it.otherWays }
            return FactUse(UserLabelUseKind.approves, (needed ?: approving.first()).cfact, otherWays = needed == null)
        }
        helped(task.saveWhen, facts, cfacts)?.let { return FactUse(UserLabelUseKind.saves, it.cfact, it.otherWays) }
        val shown = buildList {
            addAll(approveWhens)
            addAll(listOfNotNull(task.saveWhen))
            addAll(task.display?.let(::collectExpressions).orEmpty())
        }
        val named = shown.firstNotNullOfOrNull { rule -> cfacts.analyze(rule).names.firstOrNull { it in facts } }
        return named?.let { FactUse(UserLabelUseKind.tests, it, otherWays = false) }
    }
}
