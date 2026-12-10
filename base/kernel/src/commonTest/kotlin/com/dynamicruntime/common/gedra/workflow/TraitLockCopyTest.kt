package com.dynamicruntime.common.gedra.workflow

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The trait-lock refusal wording (issue #857), in `commonTest` so the source the backend's lock guard and the raw
 * editor both run is checked on both targets: names only, grouped by the workflow holding each lock.
 */
class TraitLockCopyTest {
    private val audit = LockNames("Site audit", "Audit review")
    private val followUp = LockNames("Site follow-up", "Site follow-up")

    @Test
    fun oneWorkflowReadsAsOneSentence() {
        assertEquals(
            "Site audit is locked while the form is in the Audit review workflow, so it can't be changed now.",
            TraitLockCopy.changeRefused(listOf(audit)),
        )
        assertEquals(
            "Site audit and Notes are locked while the form is in the Audit review workflow, so they can't be changed now.",
            TraitLockCopy.changeRefused(listOf(audit, LockNames("Notes", "Audit review"))),
        )
        assertEquals("You can override the lock by giving a reason.", TraitLockCopy.overrideOffer(1))
    }

    @Test
    fun severalWorkflowsSayWhichLocksWhich() {
        assertEquals(
            "Site audit is locked while the form is in the Audit review workflow and Site follow-up while it is in the " +
                "Site follow-up workflow, so they can't be changed now.",
            TraitLockCopy.changeRefused(listOf(audit, followUp)),
        )
        // One trait two workflows lock is said once.
        assertEquals(
            "Site audit is locked while the form is in the Audit review and Site follow-up workflows, so it can't be changed now.",
            TraitLockCopy.changeRefused(listOf(audit, LockNames("Site audit", "Site follow-up"))),
        )
        assertEquals(
            "The form can't be deleted while it's in the Audit review and Site follow-up workflows, which lock its Site audit " +
                "and Site follow-up.",
            TraitLockCopy.deleteRefused(listOf(audit, followUp)),
        )
    }

    @Test
    fun anOverrideRefusalNeedsNoPossessive() {
        assertEquals(
            "You can't override the lock the Site checks workflow holds on Site audit.",
            TraitLockCopy.overrideRefused(listOf(LockNames("Site audit", "Site checks"))),
        )
    }

    @Test
    fun thePagesNoteSaysWhileAndNotBy() {
        assertEquals("Locked while this form is in the Approval workflow", TraitLockCopy.lockedWhile(listOf("Approval")))
        assertEquals(
            "Locked while this claim is in the Approval and Audit workflows",
            TraitLockCopy.lockedWhile(listOf("Approval", "Audit"), "claim"),
        )
        // A workflow already called one is not called it twice.
        assertEquals("Locked while this form is in the Review workflow", TraitLockCopy.lockedWhile(listOf("Review Workflow")))
    }

    @Test
    fun aWriteRuleIsSaidInItsOwnWords() {
        val release = WriteRuleNames("Release", "The video has to be approved first.")
        assertEquals("The video has to be approved first.", TraitLockCopy.writeRefused(listOf(release)))
        // Several are told apart by their traits, named where a message does not name its own.
        assertEquals(
            "Release: The video has to be approved first. Price can't be added, changed, or removed now.",
            TraitLockCopy.writeRefused(listOf(release, WriteRuleNames("Price", TraitLockCopy.defaultWriteMessage("Price")))),
        )
        // Named means as words of its own, wherever in the message: not inside another word.
        assertEquals("Art: Set after the start date.", WriteRuleNames("Art", "Set after the start date.").line)
        assertEquals("From the start, art is set last.", WriteRuleNames("Art", "From the start, art is set last.").line)
    }
}
