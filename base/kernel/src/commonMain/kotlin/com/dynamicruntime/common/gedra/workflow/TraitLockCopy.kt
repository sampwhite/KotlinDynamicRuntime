package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.util.joinAsPhrase

/** One held lock as a message names it (issue #857): the locked trait's name and the name of the workflow holding it. */
class LockNames(val trait: String, val workflow: String)

/** One trait whose write rule does not hold (issue #2065), as a message names it: the trait's name, and what the rule says. */
class WriteRuleNames(val trait: String, val message: String) {
    /** The message where it stands among others: led by the trait's name, unless it already says it. */
    val line: String get() = if (namesTrait()) message else "$trait: $message"

    /** Whether [message] has the trait's name in it as words of its own: "Art" is not in "the start date". */
    private fun namesTrait(): Boolean {
        if (trait.isEmpty()) return true
        var at = message.indexOf(trait, ignoreCase = true)
        while (at >= 0) {
            val before = message.getOrNull(at - 1)
            val after = message.getOrNull(at + trait.length)
            if (before?.isLetterOrDigit() != true && after?.isLetterOrDigit() != true) return true
            at = message.indexOf(trait, at + 1, ignoreCase = true)
        }
        return false
    }
}

/**
 * The wording of a trait-lock refusal (issue #857), in the kernel so the backend's lock guard and the raw editor --
 * which catches a locked change before sending it -- say the same refusal the same way, whichever side catches it.
 * Names only, as the pages show them: a trait's title (or its humanized id) and a workflow's label, never an id.
 *
 * A lock is said to hold **while the form is in the workflow** (issue #2065): "locked by Approval" reads as though
 * approving is what locked it. A trait's write rule has words of its own, beside these.
 */
@Suppress("ConstPropertyName")
object TraitLockCopy {
    /**
     * The whole form locked for the caller (issue #1433): kept to its owner (`kdr:ownerOnly`), and the caller an editor
     * who is neither its owner nor a reviewer of its current work. The guard's refusal and the pages' notice alike.
     */
    const val keptToOwner = "This form is kept to its owner and its reviewers, so you can see it but not change it."

    /**
     * The pages' note on a locked trait: "Locked while this form is in the Audit review workflow". [form] is the client's
     * word for a form.
     */
    fun lockedWhile(workflows: List<String>, form: String = "form"): String =
        "Locked while this $form is in ${workflowsOf(workflows)}"

    /**
     * A change to locked traits: "Site audit is locked while the form is in the Audit review workflow, so it can't be
     * changed now." -- or, with traits locked by different workflows, each with its own: "Site audit is locked while the
     * form is in the Audit review workflow and Follow-up while it is in the Site follow-up workflow, so they can't be
     * changed now."
     */
    fun changeRefused(locks: List<LockNames>): String {
        // The traits the same workflows lock, said together.
        val byWorkflows = locks.groupBy({ it.trait }, { it.workflow }).entries.groupBy({ it.value.toSet() }, { it.key })
        val parts = byWorkflows.entries.mapIndexed { i, (workflows, traits) ->
            val where = workflowsOf(workflows.toList())
            if (i == 0) {
                "${joinAsPhrase(traits)} ${if (traits.size == 1) "is" else "are"} locked while the form is in $where"
            } else {
                "${joinAsPhrase(traits)} while it is in $where"
            }
        }
        val one = locks.distinctBy { it.trait }.size == 1
        return "${joinAsPhrase(parts)}, so ${if (one) "it" else "they"} can't be changed now."
    }

    /** What follows [changeRefused] for someone every lock allows to override. */
    fun overrideOffer(lockCount: Int): String =
        "You can override the ${if (lockCount == 1) "lock" else "locks"} by giving a reason."

    /**
     * An override asked of locks the caller may not override: "You can't override the lock the Audit review workflow holds
     * on Site audit." -- no possessive, so a label ending in "s" reads as well as any other.
     */
    fun overrideRefused(locks: List<LockNames>): String =
        "You can't override " + joinAsPhrase(locks.map { "the lock ${workflowsOf(listOf(it.workflow))} holds on ${it.trait}" }) + "."

    /**
     * A delete of a form holding locked traits: "The form can't be deleted while it's in the Audit review workflow, which
     * locks its Site audit."
     */
    fun deleteRefused(locks: List<LockNames>): String {
        val workflows = locks.map { it.workflow }.distinct()
        return "The form can't be deleted while it's in ${workflowsOf(workflows)}, which " +
            "${if (workflows.size == 1) "locks" else "lock"} its ${joinAsPhrase(locks.map { it.trait }.distinct())}."
    }

    /** What a trait's write rule says (issue #2065) when its configuration gives no message. */
    fun defaultWriteMessage(trait: String): String = "$trait can't be added, changed, or removed now."

    /**
     * A write to traits whose write rules do not hold (issue #2065): the rule's own message, and with several, each as its
     * [WriteRuleNames.line], since a message need not name its trait.
     */
    fun writeRefused(rules: List<WriteRuleNames>): String =
        rules.singleOrNull()?.message ?: rules.joinToString(" ") { it.line }

    /**
     * [labels] as a sentence names workflows: "the Audit review workflow", "the Audit review and Site follow-up workflows".
     * A label that already ends in the word is not given it twice.
     */
    private fun workflowsOf(labels: List<String>): String {
        val word = "workflow"
        val names = labels.distinct().map { if (it.endsWith(" $word", ignoreCase = true)) it.dropLast(word.length + 1) else it }
        return "the ${joinAsPhrase(names)} $word${if (names.size == 1) "" else "s"}"
    }
}
