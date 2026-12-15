package com.dynamicruntime.common.user

import com.dynamicruntime.common.schema.JsonMappable
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toOptLong
import com.dynamicruntime.common.util.toOptStr

/**
 * The wire names of what a user label does (issue #1658): a [UserLabelDetail] per label a client suggests, each with
 * the [UserLabelUse]s its configuration makes of it. In the kernel so the Users editor reads the backend's answer, and words
 * it, with the code that wrote it.
 */
@Suppress("ConstPropertyName")
object ULU {
    /** On the label-suggestions read: a [UserLabelDetail] per suggested label, in the client's order. */
    const val details = "details"

    const val label = "label"
    const val uses = "uses"

    /** The client's own sentence about the label (issue #1660), from its definition's `userLabelNotes`. */
    const val note = "note"

    /** How many enabled users of the client carry the label, as the caller sees them. */
    const val carriers = "carriers"

    const val kind = "kind"
    const val workflowId = "workflowId"
    const val workflowLabel = "workflowLabel"
    const val taskId = "taskId"
    const val taskLabel = "taskLabel"

    /**
     * The fact a holder of the label has, which the use is made of: one a task's `userHasLabel` function emits, or one of
     * the client's own the label gives (issue #2082).
     */
    const val cfact = "cfact"

    /** What the use is of, as the client's page names it, when that is not a task: a trait, a form type, a menu entry. */
    const val subject = "subject"

    /** Whether the same can be allowed to somebody with no label at all (issue #2082), so lacking it rules nothing out. */
    const val otherWays = "otherWays"

    /** The other labels that can allow the same without this one (issue #2082). */
    const val otherLabels = "otherLabels"

    /** When the use holds only for some forms (issue #1937), what they are, as a sentence ends: "Region is Southwest". */
    const val condition = "condition"
}

/**
 * What a client's configuration does with a user label (issue #1658). A label grants nothing itself; these are the ways
 * the client's workflows, and the rest of its configuration (issue #2082), give it meaning, worked out from the
 * configuration and never stored.
 *
 * A holder has the facts the label gives: those a task's `userHasLabel` function emits, on that task, and the client's own
 * facts that name the label (`CFactDef.userLabel`), in any rule about the caller.
 */
@Suppress("EnumEntryName")
enum class UserLabelUseKind {
    /** A fact the label gives helps meet a task's approval rule: a holder may approve the task. */
    approves,

    /** A fact the label gives helps meet a task's rule for who may save it: a holder may save the task. */
    saves,

    /** A fact the label gives only changes what a task shows. */
    tests,

    /** A task's approval rule, or its rule for who may save it, holds against a fact the label gives (`~isAuditor`). */
    blocks,

    /** The workflow is restricted to the holders of some labels, this one among them, and its administrators. */
    sees,

    /**
     * A task's `ctaFilterByUser` reads a user field requiring it (issue #1937): a holder may be named there and be
     * assigned the task, and is among those it waits on while nobody is named. A templated label's (`region-${region}`)
     * use has the values it is required under as its [UserLabelUse.condition].
     */
    assigned,

    /** A fact the label gives helps meet a lock's `overrideWhen`: a holder may change the locked trait anyway. */
    overrides,

    /** A fact the label gives helps meet a form type's `setWhen`: a holder may set a form to the type. No workflow's. */
    setsType,

    /** A fact the label gives helps meet a trait's `readWhen`: a holder is given the trait. No workflow's. */
    reads,

    /** A fact the label gives helps meet a menu entry's condition: a holder is offered the entry. No workflow's. */
    menu,

    /**
     * The label gives one of the client's own facts. Said beside what the fact was found to do, since a fact can be tested
     * where no other kind looks: a field's `g-visibleWhen`, a Home card, a page. No workflow's.
     */
    gives,
}

/**
 * One thing a client's configuration does with a user label (issue #1658): the workflow, for a workflow's use, and for a
 * task's the task; the fact of a holder's it is made of; and for a use of something else -- a trait, a form type, a menu
 * entry -- that thing's name as its [subject] (issue #2082). The labels are as the client's page shows them, fragment
 * pulls resolved. A use that holds only for some forms says which in [condition]: "Region is Southwest". One that can be
 * allowed to somebody with no label, such as a trait read by a reviewer or once it is decided, has [otherWays]; one another
 * label can allow instead names it in [otherLabels].
 */
class UserLabelUse(
    val kind: UserLabelUseKind,
    val workflowId: String? = null,
    val workflowLabel: String? = null,
    val taskId: String? = null,
    val taskLabel: String? = null,
    val cfact: String? = null,
    val condition: String? = null,
    val subject: String? = null,
    val otherWays: Boolean = false,
    val otherLabels: List<String> = emptyList(),
) : JsonMappable {
    override fun toJsonMap(): Map<String, Any?> = buildMap {
        put(ULU.kind, kind.name)
        workflowId?.let { put(ULU.workflowId, it) }
        workflowLabel?.let { put(ULU.workflowLabel, it) }
        taskId?.let { put(ULU.taskId, it) }
        taskLabel?.let { put(ULU.taskLabel, it) }
        cfact?.let { put(ULU.cfact, it) }
        condition?.let { put(ULU.condition, it) }
        subject?.let { put(ULU.subject, it) }
        if (otherWays) put(ULU.otherWays, true)
        if (otherLabels.isNotEmpty()) put(ULU.otherLabels, otherLabels)
    }

    /** The [condition] as the end of a sentence: " while Region is Southwest", or nothing. */
    private val whileCondition: String get() = condition?.let { " while $it" } ?: ""

    /** The task as a sentence names it, quoted; its id when it has no label. */
    val taskName: String get() = "“${taskLabel ?: taskId ?: ""}”"

    /** The workflow as a sentence names it, quoted. */
    val workflowName: String get() = "“${workflowLabel ?: workflowId ?: ""}”"

    /** What the use is of, as a sentence names it, quoted. */
    val subjectName: String get() = "“${subject ?: ""}”"

    /**
     * What a holder of the label can do, as a sentence: "Approves “Approve the plan” in “Plan the logistics”". The one
     * wording, so the Users editor and any warning say the same thing.
     */
    val sentence: String
        get() = when (kind) {
            UserLabelUseKind.approves -> "Approves $taskName in $workflowName"
            UserLabelUseKind.saves -> "Saves $taskName in $workflowName"
            UserLabelUseKind.tests -> "Changes what $taskName in $workflowName shows"
            UserLabelUseKind.blocks -> "Can keep a holder from saving or approving $taskName in $workflowName"
            UserLabelUseKind.sees -> "Sees $workflowName, which is restricted to the holders of its labels"
            UserLabelUseKind.assigned -> "Can be assigned $taskName in $workflowName$whileCondition"
            UserLabelUseKind.overrides -> "Overrides the lock on $subjectName in $workflowName"
            UserLabelUseKind.setsType -> "Sets a form's type to $subjectName"
            UserLabelUseKind.reads -> "Sees $subjectName on a form"
            UserLabelUseKind.menu -> "Is offered $subjectName in the menu"
            UserLabelUseKind.gives -> "Gives the fact “${cfact ?: ""}”, which the client's rules can test"
        }

    /**
     * What somebody without the label cannot do, as a verb phrase completing "can't …": "approve “Approve the plan” in
     * “Plan the logistics”". Null for a kind that withholds nothing a person would miss -- what a task shows, a menu entry,
     * which is an offer and not a permission, and a fact itself -- and for a use somebody with no label can have
     * ([otherWays]). One of the [otherLabels] may still allow it, which whoever says this has to allow for.
     */
    val withheld: String?
        get() = if (otherWays) null else when (kind) {
            UserLabelUseKind.approves -> "approve $taskName in $workflowName"
            UserLabelUseKind.saves -> "save $taskName in $workflowName"
            UserLabelUseKind.sees -> "see $workflowName"
            UserLabelUseKind.assigned -> "be assigned $taskName in $workflowName$whileCondition"
            UserLabelUseKind.overrides -> "override the lock on $subjectName in $workflowName"
            UserLabelUseKind.setsType -> "set a form's type to $subjectName"
            UserLabelUseKind.reads -> "see $subjectName on a form"
            UserLabelUseKind.tests, UserLabelUseKind.blocks, UserLabelUseKind.menu, UserLabelUseKind.gives -> null
        }

    companion object {
        /** A use read off the wire; a kind that is none is null, so a newer backend's kind is skipped, not fatal. */
        fun fromJson(m: Map<String, Any?>): UserLabelUse? {
            val kind = UserLabelUseKind.entries.firstOrNull { it.name == m[ULU.kind].toOptStr() } ?: return null
            return UserLabelUse(
                kind = kind,
                workflowId = m[ULU.workflowId].toOptStr(),
                workflowLabel = m[ULU.workflowLabel].toOptStr(),
                taskId = m[ULU.taskId].toOptStr(),
                taskLabel = m[ULU.taskLabel].toOptStr(),
                cfact = m[ULU.cfact].toOptStr(),
                condition = m[ULU.condition].toOptStr(),
                subject = m[ULU.subject].toOptStr(),
                otherWays = m[ULU.otherWays] == true,
                otherLabels = m[ULU.otherLabels].toJsonListOfStrings(),
            )
        }
    }
}

/**
 * A label a client suggests (issue #1658), with what its configuration does with it ([uses], empty when none names it), how
 * many of the client's enabled users carry it ([carriers]), counted among those the caller sees, and the client's own
 * sentence about it ([note], issue #1660), when it wrote one.
 */
class UserLabelDetail(
    val label: String,
    val uses: List<UserLabelUse>,
    val carriers: Int,
    val note: String? = null,
) : JsonMappable {
    override fun toJsonMap(): Map<String, Any?> = buildMap {
        put(ULU.label, label)
        note?.let { put(ULU.note, it) }
        put(ULU.uses, uses.map { it.toJsonMap() })
        put(ULU.carriers, carriers)
    }

    companion object {
        fun fromJson(m: Map<String, Any?>): UserLabelDetail = UserLabelDetail(
            label = m[ULU.label].toOptStr() ?: "",
            uses = m[ULU.uses].toJsonListOfMaps().mapNotNull { UserLabelUse.fromJson(it) },
            carriers = (m[ULU.carriers].toOptLong() ?: 0L).toInt(),
            note = m[ULU.note].toOptStr(),
        )

        /** The details on a label-suggestions answer ([ULU.details]); empty from a backend that sends none. */
        fun listFrom(answer: Map<String, Any?>): List<UserLabelDetail> = answer[ULU.details].toJsonListOfMaps().map { fromJson(it) }
    }
}

/** [items] as a sentence lists them: "a", "a or b", "a, b, or c". */
fun joinedWithOr(items: List<String>): String = joinedWith(items, "or")

/** [items] as a sentence lists them, all together: "a", "a and b", "a, b, and c". */
fun joinedWithAnd(items: List<String>): String = joinedWith(items, "and")

/** [items] joined as a sentence lists them, the last after [conjunction], with the serial comma past two. */
private fun joinedWith(items: List<String>, conjunction: String): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    2 -> "${items[0]} $conjunction ${items[1]}"
    else -> items.dropLast(1).joinToString(", ") + ", $conjunction " + items.last()
}

/**
 * What goes undone for want of a label nobody carries (issue #1661), a sentence per such label: "Nobody carries
 * “reviewer”, so nobody can approve “Approve the plan” in “Plan the logistics”." A restricted workflow, and a trait
 * with a read rule, is still seen by the client's administrators, which the sentence says. A label whose uses withhold
 * nothing, or that somebody carries, says nothing, and nor does a use another label allows while somebody carries that one
 * ([UserLabelUse.otherLabels]), or when its carriers are not known here. The count is of the users the caller sees, so an
 * administrator confined to an organization is told about their own. A notice, never a refusal: a new client starts with
 * nobody labeled.
 */
fun nobodyCarriesWarnings(details: List<UserLabelDetail>): List<String> {
    val uncarried = details.filter { it.carriers <= 0 }.mapTo(HashSet()) { it.label }
    return details.filter { it.label in uncarried }.mapNotNull { d ->
        val undone = d.uses.filter { use -> use.otherLabels.all { it in uncarried } }
        val acts = undone.filter { it.kind in actingKinds }.mapNotNull { it.withheld }.distinct()
        val sees = undone.filter { it.kind in seeingKinds }.mapNotNull { it.withheld }.distinct()
        val parts = listOfNotNull(
            acts.takeIf { it.isNotEmpty() }?.let { "nobody can ${joinedWithOr(it)}" },
            sees.takeIf { it.isNotEmpty() }?.let { "only the client's administrators can ${joinedWithOr(it)}" },
        )
        if (parts.isEmpty()) null else "Nobody carries “${d.label}”, so ${parts.joinToString(", and ")}."
    }
}

/**
 * The uses that let a holder act -- approve, save, or be assigned a task, override a lock, or set a form's type -- which
 * nobody can do when nobody holds it.
 */
private val actingKinds = setOf(
    UserLabelUseKind.approves, UserLabelUseKind.saves, UserLabelUseKind.assigned, UserLabelUseKind.overrides,
    UserLabelUseKind.setsType,
)

/** The uses that let a holder see something, which the client's administrators see whoever holds it. */
private val seeingKinds = setOf(UserLabelUseKind.sees, UserLabelUseKind.reads)
