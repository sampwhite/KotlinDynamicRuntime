package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactParser
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.ClientWorkflowEdit
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.traitDataTypeIn
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser
import com.dynamicruntime.common.user.UserFieldLabels
import com.dynamicruntime.common.user.UserLabelUse
import com.dynamicruntime.common.user.UserLabelUseKind
import com.dynamicruntime.common.user.fieldAtPath
import com.dynamicruntime.common.user.joinedWithAnd
import com.dynamicruntime.common.user.joinedWithOr
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr

/**
 * What a client's workflows do with each user label (issue #1658), worked out on read from the workflows the client
 * runs -- so the Users editor can say why a person might need a label, and never states a meaning the configuration
 * does not give it.
 *
 * Three kinds of use, as a label means something in only three places:
 *  - **A task's `userHasLabel` function** ([ULH]): the fact it emits for a viewer carrying the label, classified by what
 *    the task's rules do with it -- an approval rule naming it ([UserLabelUseKind.approves]), a rule for who may save
 *    ([UserLabelUseKind.saves]), or neither ([UserLabelUseKind.tests], a display branch, say).
 *  - **A task's `ctaFilterByUser` function** ([CFU], issue #1937): the labels the user field it reads requires, whom
 *    the task may be assigned to ([UserLabelUseKind.assigned]). A templated label (`region-${region}`) is each label it
 *    can come to, over the closed choices of the fields it reads, with the choices it is required under as the use's
 *    condition; one reading a field with no closed choices names no label anybody could be told to hold, and is left out.
 *  - **A restricted workflow's visibility** naming the label ([UserLabelUseKind.sees]).
 *
 * A workflow turned off (issue #1635) is skipped: while off it asks nothing of anybody.
 */
object UserLabelUseReader {
    /** Each label [client]'s workflows use, to its uses in workflow and task order. A label none uses is absent. */
    fun usesByLabel(cxt: KdrCxt, client: String): Map<String, List<UserLabelUse>> {
        val params = WorkflowParamsService.get(cxt)
        val out = linkedMapOf<String, MutableList<UserLabelUse>>()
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
                // Only a function that resolved: one dropped as a config problem asks nothing of anybody.
                val resolvedFns = task.resolvedFunctions.mapTo(HashSet()) { it.fn }
                fun use(label: String, kind: UserLabelUseKind, cfact: String? = null, condition: String? = null) {
                    out.getOrPut(label) { mutableListOf() }.add(
                        UserLabelUse(kind, def.workflowId, workflowLabel, task.id, taskLabel, cfact, condition),
                    )
                }
                for (usage in task.functionUsages) {
                    if (usage.fn !in resolvedFns) continue
                    when (usage.fn) {
                        ULH.fn -> {
                            val label = usage.initData[ULH.label].toOptStr() ?: continue
                            val cfact = usage.initData[ULH.cfact].toOptStr() ?: continue
                            use(label, kindOf(task, cfact), cfact = cfact)
                        }
                        CFU.fn -> {
                            val trait = usage.initData[CFU.trait].toOptStr() ?: continue
                            val valuePath = usage.initData[CFU.valuePath].toOptStr() ?: continue
                            val data = traitDataTypeIn(union, trait) ?: continue
                            for ((label, condition) in assignedLabels(data, valuePath)) {
                                use(label, UserLabelUseKind.assigned, condition = condition)
                            }
                        }
                    }
                }
            }
            val visibility = resolved.visibility
            if (visibility.mode == WfVisibilityMode.restricted) {
                for (label in visibility.labels) {
                    out.getOrPut(label) { mutableListOf() }.add(
                        UserLabelUse(UserLabelUseKind.sees, def.workflowId, workflowLabel),
                    )
                }
            }
        }
        return out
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
     * What [task] does with [cfact], the fact its `userHasLabel` emits: lets its holder approve when the approval's rule
     * -- any of its steps' rules, issue #1702 -- names it (the default rule names `kdr:reviewer`), save when the rule for
     * who may save names it, and otherwise only changes what the task shows. The names as the cfact grammar reads them,
     * so a rooted name is not split.
     */
    fun kindOf(task: WfTask, cfact: String): UserLabelUseKind {
        fun names(rule: String?) = rule != null && cfact in CFactParser.analyze(rule, emptySet()).names
        return when {
            task.approval?.approveWhens?.any { names(it) } == true -> UserLabelUseKind.approves
            names(task.saveWhen) -> UserLabelUseKind.saves
            else -> UserLabelUseKind.tests
        }
    }
}
