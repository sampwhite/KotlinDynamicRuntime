package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.workflow.TraitLockCopy
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.gedra.workflow.WVF
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Trait locks on the page side (issue #857): reading the locks the backend reports, and the raw editor's handling of
 * a locked section -- left out when untouched, reported when changed -- and the override on the patch.
 */
class TraitLockViewTest {
    @Test
    fun locksParse() {
        val locks = parseTraitLocks(
            listOf(
                mapOf(WFD.traitId to "acmeSiteAudit", WFD.workflowId to "auditReview", WFD.label to "Audit review", WVF.canOverride to true),
                // No trait: nothing to lock.
                mapOf(WFD.workflowId to "x"),
            ),
        )
        val lock = locks.single()
        assertEquals(listOf("acmeSiteAudit", "auditReview", "Audit review"), listOf(lock.traitId, lock.workflowId, lock.label))
        assertTrue(lock.canOverride)
    }

    @Test
    fun theLocksAnswerSaysWhenTheWholeFormIsKeptToItsOwner() {
        // Issue #1433: the trait locks as before, and the whole form read-only only when the answer says so.
        val kept = parseFormLocks(mapOf(WVF.lockedTraits to emptyList<Any?>(), WVF.keptToOwner to true))
        assertTrue(kept.keptToOwner)
        assertEquals(emptyList(), kept.traits)
        val open = parseFormLocks(mapOf(WVF.lockedTraits to listOf(mapOf(WFD.traitId to "t", WFD.label to "W"))))
        assertFalse(open.keptToOwner)
        assertEquals(listOf("t"), open.traits.map { it.traitId })
    }

    @Test
    fun theLocksAnswerSaysWhatAChangeWouldReverse() {
        // Issue #2054: each trait an approval shows, with the approval's name; the trait's name falls back as a lock's does.
        fun reverse(traitId: String, name: String?, approval: String) =
            mapOf(WFD.traitId to traitId, WVF.traitName to name, WFD.workflowId to "settle", WVF.approvalName to approval)
        val locks = parseFormLocks(
            mapOf(
                WVF.editReverses to listOf(
                    reverse("incident", "Incident", "Approve the outcome"),
                    reverse("assessment", "Assessment", "Approve the outcome"),
                    reverse("acmeSiteAudit", null, "Sign it off"),
                ),
            ),
        )
        assertEquals(listOf("Incident", "Assessment", "Acme site audit"), locks.editReverses.map { it.traitName })
        assertEquals(
            listOf(
                "Saving a change to Incident or Assessment reverses “Approve the outcome”, which then has to be given again.",
                "Saving a change to Acme site audit reverses “Sign it off”, which then has to be given again.",
            ),
            editReversesLines(locks.editReverses),
        )
        // On a task, under the trait: the approvals alone, since the trait is the one being changed.
        assertEquals(
            "Saving a change here reverses “Approve the outcome”, which then has to be given again.",
            editReversesHere(locks.editReverses.take(1)),
        )
        assertEquals(
            "Saving a change here reverses “Approve the outcome” and “Sign it off”, which then have to be given again.",
            editReversesHere(locks.editReverses),
        )
        assertNull(editReversesHere(emptyList()))
        assertEquals(emptyList(), parseFormLocks(emptyMap()).editReverses)
        // A trait locked for the caller is left out of the raw editor's lines, and an approval left with none has no line.
        assertEquals(
            listOf("Saving a change to Incident reverses “Approve the outcome”, which then has to be given again."),
            editReversesLines(locks.editReverses, locked = setOf("assessment", "acmeSiteAudit")),
        )
    }

    @Test
    fun aChangeThatReversesAnApprovalSaysWhatGoesWithIt() {
        // Issue #2067: the traits an approval takes from the form, said once each after what it reverses.
        val reverses = parseEditReverses(
            listOf(
                mapOf(WFD.traitId to "clip", WVF.traitName to "Clip", WFD.workflowId to "v", WVF.approvalName to "Approve",
                    WVF.removes to listOf("Release")),
                mapOf(WFD.traitId to "clip", WVF.traitName to "Clip", WFD.workflowId to "v", WVF.approvalName to "Publish",
                    WVF.removes to listOf("Release", "Schedule")),
            ),
        )
        assertEquals(
            "Saving a change here reverses “Approve” and “Publish”, which then have to be given again. " +
                "It also removes Release and Schedule from the form.",
            editReversesHere(reverses),
        )
        assertEquals(
            listOf(
                "Saving a change to Clip reverses “Approve”, which then has to be given again. It also removes Release from the form.",
                "Saving a change to Clip reverses “Publish”, which then has to be given again. " +
                    "It also removes Release and Schedule from the form.",
            ),
            editReversesLines(reverses),
        )
    }

    @Test
    fun approvalsOfTwoWorkflowsAreToldApartByTheirWorkflow() {
        // Issue #2054: two workflows each with an approval named "Approve" are two lines, each naming its workflow.
        val reverses = parseEditReverses(
            listOf(
                mapOf(WFD.traitId to "incident", WVF.traitName to "Incident", WFD.workflowId to "settle", WFD.label to "Settlement",
                    WVF.approvalName to "Approve"),
                mapOf(WFD.traitId to "evidence", WVF.traitName to "Evidence", WFD.workflowId to "audit", WFD.label to "Audit",
                    WVF.approvalName to "Approve"),
            ),
        )
        assertEquals(
            listOf(
                "Saving a change to Incident reverses “Approve” of Settlement, which then has to be given again.",
                "Saving a change to Evidence reverses “Approve” of Audit, which then has to be given again.",
            ),
            editReversesLines(reverses),
        )
        assertEquals(
            "Saving a change here reverses “Approve” of Settlement and “Approve” of Audit, which then have to be given again.",
            editReversesHere(reverses),
        )
        // A workflow without a label is named by its id.
        assertEquals("audit", parseEditReverses(listOf(mapOf(WFD.traitId to "t", WFD.workflowId to "audit"))).single().workflowLabel)
    }

    @Test
    fun aLockCarriesTheNameTheServerGivesAndFallsBackToTheHumanizedId() {
        val locks = parseTraitLocks(
            listOf(
                mapOf(WFD.traitId to "acmeSiteAudit", WVF.traitName to "Site audit", WFD.label to "Audit review"),
                mapOf(WFD.traitId to "acmeSiteFollowUp", WFD.label to "Site follow-up"),
            ),
        )
        assertEquals(listOf("Site audit", "Acme site follow up"), locks.map { it.name })
        // The page's own refusal reads as the server's does.
        assertEquals(
            "Site audit is locked while the form is in the Audit review workflow, so it can't be changed now.",
            TraitLockCopy.changeRefused(listOf(locks.first().names)),
        )
    }

    @Test
    fun aTraitTwoWorkflowsLockKeepsBothLocksOnTheView() {
        val lock = { wf: String -> mapOf(WFD.traitId to "audit", WFD.workflowId to wf, WFD.label to wf, WVF.canOverride to false) }
        val view = parseWorkflowView(mapOf(WVF.found to true, WVF.lockedTraits to listOf(lock("review"), lock("followUp"))))!!
        assertEquals(listOf("review", "followUp"), view.lockedTraits["audit"]?.map { it.workflowId })
    }

    @Test
    fun aSectionIsNotedOnlyWhenItsTraitIsLocked() {
        val locks = parseTraitLocks(
            listOf(
                mapOf(WFD.traitId to "audit", WFD.workflowId to "review", WFD.label to "Audit review"),
                mapOf(WFD.traitId to "audit", WFD.workflowId to "followUp", WFD.label to "Site follow-up"),
            ),
        )
        assertEquals("Locked while this form is in the Audit review and Site follow-up workflows.", lockNoteFor(locks, "audit"))
        assertNull(lockNoteFor(locks, "notes"))
        assertNull(lockNoteFor(locks, null))
        assertNull(lockNoteFor(emptyList(), "audit"))
    }

    @Test
    fun aTraitItsWriteRuleHoldsIsSaidInTheRulesWords() {
        val says = "Release is set once the video is approved."
        val held = parseTraitLocks(
            listOf(
                mapOf(
                    WFD.traitId to "audit", WVF.traitName to "Audit", WFD.workflowId to "review", WFD.label to "Review",
                    WVF.canOverride to true,
                ),
                mapOf(WFD.traitId to "release", WVF.traitName to "Release", WVF.writeMessage to says, WVF.canOverride to false),
            ),
        )
        assertEquals(says, lockNoteFor(held, "release"))
        assertEquals(listOf(says), heldLines(held.filter { it.traitId == "release" }, "video"))
        // The raw editor's notice: the rule, which names its trait, then the lock, which alone may be overridden.
        assertEquals(
            listOf(
                says,
                "Locked while this video is in the Review workflow: Audit. Changes to it can't be saved unless you override " +
                    "the lock, by Save.",
            ),
            heldNotice(held, "video"),
        )
        assertEquals(emptyList(), heldNotice(emptyList()))
        assertEquals(listOf("audit"), held.workflowLocks().map { it.traitId })
        assertEquals(says, TraitLockCopy.writeRefused(held.writeRules()))
    }

    @Test
    fun noOverrideIsOfferedOfALockOnATraitItsRuleHoldsToo() {
        fun lock(traitId: String) = TraitLock(traitId, "review", "Review", canOverride = true)
        val rule = TraitLock("release", "", "", canOverride = false, writeMessage = "Release comes after the approval.")
        assertEquals(false, listOf(lock("release"), rule).anyOverridable())
        assertEquals(
            listOf(
                "Release comes after the approval.",
                "Locked while this form is in the Review workflow: Release. Changes to it can't be saved.",
            ),
            heldNotice(listOf(lock("release"), rule)),
        )
        // Another trait's lock may still be overridden.
        assertEquals(true, listOf(lock("release"), rule, lock("audit")).anyOverridable())
    }

    @Test
    fun aTraitChoiceLeavesOutWhatCouldNotBeSaved() {
        fun branch(id: String) = mapOf(
            "type" to "object", "properties" to mapOf(GE.traitId to mapOf("const" to id)), "required" to listOf(GE.traitId),
        )
        val union = mapOf(
            "oneOf" to listOf(branch("title"), branch("release")), "discriminator" to mapOf("propertyName" to GE.traitId),
        )
        val variants = parseSchemaTypes(mapOf("t.Entry" to union)).getValue("t.Entry").variants!!
        assertEquals(listOf("title", "release"), offeredBranches(variants, null, emptySet()))
        assertEquals(listOf("title"), offeredBranches(variants, "title", setOf("release")))
        // One already chosen stays, to be read by its name.
        assertEquals(listOf("title", "release"), offeredBranches(variants, "release", setOf("release")))
    }

    @Test
    fun editIsOfferedOnlyOverAStepTheCallerCanEdit() {
        val type = parseSchemaTypes(mapOf("t.Note" to mapOf("type" to "object"))).getValue("t.Note")
        fun task(id: String, traitId: String, canSave: Boolean) = WfTaskView(
            id, id, traits = listOf(WfTraitView(traitId, false, type, "t.Note", null)),
            saves = listOf(WfSaveView("s", "Save", "edit")), canSave = canSave,
        )
        val contact = task("contact", "userInfo", canSave = true)
        val followUp = task("followUp", "siteFollowUp", canSave = false)
        val audit = task("audit", "siteAudit", canSave = true)
        val view = WorkflowView(
            workflowId = "siteFollowUp", entry = WfEntry.normal.name, showTaskList = true,
            tasks = listOf(contact, followUp, audit), cfacts = emptyMap(),
            phase = WfPhase.engageable.name, engaged = true,
            lockedTraits = mapOf("siteAudit" to listOf(TraitLock("siteAudit", "review", "Audit review", false))),
        )
        // Workable, since the contact step is theirs...
        assertTrue(view.canWork)
        assertTrue(view.offersEdit(contact))
        // ...but not over someone else's step, nor one whose only trait is locked for them.
        assertFalse(view.offersEdit(followUp))
        assertFalse(view.offersEdit(audit))
        // Every task on the page at once: Edit whenever any of them is workable.
        assertTrue(view.offersEdit(null))
    }

    private fun edit(traitId: String, value: String) =
        mapOf(GED.action to "addOrReplace", GE.traitId to traitId, GE.data to mapOf("v" to value))

    private fun target(vararg edits: Map<String, Any?>) = mapOf(GDF.gedraId to "g1", GPF.edits to edits.toList())

    @Test
    fun anUntouchedLockedSectionIsLeftOutAndAChangedOneReported() {
        val seeded = target(edit("audit", "a"), edit("notes", "n"))
        // Untouched: dropped, so it cannot trip its lock; the unlocked section rides along as ever.
        val untouched = splitLockedEdits(target(edit("audit", "a"), edit("notes", "n2")), seeded, setOf("audit"))
        assertEquals(listOf(edit("notes", "n2")), untouched.target[GPF.edits])
        assertEquals(emptyList(), untouched.changedLocked)
        // Changed: kept, and named -- only an override may send it.
        val changed = splitLockedEdits(target(edit("audit", "b"), edit("notes", "n")), seeded, setOf("audit"))
        assertEquals(listOf("audit"), changed.changedLocked)
        assertEquals(2, (changed.target[GPF.edits] as List<*>).size)
        // Nothing locked: the target as it was.
        assertEquals(seeded, splitLockedEdits(seeded, seeded, emptySet()).target)
    }

    @Test
    fun anOverrideRidesThePatchOnlyWhenGiven() {
        assertEquals("typo", formDocPatchBody(target(), overrideReason = "typo")[GPF.overrideReason])
        assertFalse(formDocPatchBody(target()).containsKey(GPF.overrideReason))
        assertNull(formDocPatchBody(target())[GPF.overrideReason])
    }
}
