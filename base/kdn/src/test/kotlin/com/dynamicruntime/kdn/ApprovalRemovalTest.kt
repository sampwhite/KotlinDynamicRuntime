package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfApprovalStep
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The traits that go with an approval taken away (issue #2067). Over a client of its own, whose `review` workflow records
 * notes, is approved (`a`, which reverses on an edit of the notes and removes the release), has the release set by an
 * administrator alone (locked to its task, and written only while `a` stands), records an extra, and is signed off in two
 * steps (`b`, which removes the extra). Its `publish` workflow has an approval that shows the release and reverses on a
 * change to it, and removes nothing.
 *
 * Reversing an approval, an edit that reverses it, and withdrawing the form each remove the traits of the approvals they
 * take away that were whole, whatever the lock and the rule say, and record them on the trail. Each removal reverses the
 * approvals elsewhere that showed it. The removal and the act are one transaction. The view says beforehand what would go.
 * A trait a form can't do without is a configuration problem.
 */
class ApprovalRemovalTest : StringSpec({
    val cxt = TestInstances.default("approvalRemoval2067")
    val client = "rm2067"
    val review = "review"
    val publish = "publish"

    fun clientDef(id: String) = ClientDef(
        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
    )

    /** The traits and the two workflows, with what [aRemoves] names in place of the release. */
    fun GedraConfigBuilder.reviewAndPublish(aRemoves: List<String> = listOf("release")) {
        cfact("aApproved", "Review", "The notes were approved.", scope = CScope.engagement)
        cfact("bApproved", "Review", "The review was signed off.", scope = CScope.engagement)
        cfact("pApproved", "Publish", "The release was approved for publishing.", scope = CScope.engagement)
        trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "Notes.") { property("text", "The notes.") }
        trait(
            "ReleaseEntry", "release", setOf(GedraDataType.formDoc), "The release.",
            writeWhen = "aApproved", writeMessage = "The release is set once the notes are approved.",
        ) { property("text", "The release note.") }
        trait("ExtraEntry", "extra", setOf(GedraDataType.formDoc), "An extra.") { property("text", "The extra.") }
        workflow(review, WfEntry.normal) {
            task("record", "Record the notes") { trait("notes") }
            task("a", "Approve the notes") {
                approval(
                    "aApproved", "Approve the notes.", "Approve", reverseOnEdit = true, removesTraits = aRemoves, label = "Notes approval",
                )
                function(userHasLabel { label = "reviewer" })
            }
            task("rel", "Release it") {
                trait("release")
                save("save", "Save", WfSaveKind.edit)
                saveWhen(CFACTS.hasAdminLevel)
            }
            lock("release", writableVia = "rel")
            task("more", "Record the extra") { trait("extra") }
            task("b", "Sign it off") {
                approvalSteps(
                    "bApproved",
                    listOf(
                        WfApprovalStep("look", "First look", "Look it over.", "Looked", null, null, null),
                        WfApprovalStep("sign", "Sign-off", "Sign it off.", "Sign off", null, null, null),
                    ),
                    removesTraits = listOf("extra"),
                )
                function(userHasLabel { label = "reviewer" })
            }
        }
        workflow(publish, WfEntry.normal) {
            task("p", "Publish it") {
                approval("pApproved", "Publish the release.", "Publish", showTraits = listOf("release"), reverseOnEdit = true)
                function(userHasLabel { label = "reviewer" })
            }
        }
    }

    fun write(on: KdrCxt, config: GedraConfig) =
        GedraConfigService.get(on).writeConfig(on.mkSubContext("setup", config.gedraId.client).also { it.userId = 20671L }, config)

    write(cxt, gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) { defineClient(clientDef(client)); reviewAndPublish() })
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))
    val fullAdmin = TestUser.createFullAdmin(cxt, "full@$client.test")

    fun entry(traitId: String, text: String) = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))

    fun patch(gid: String, vararg edits: Pair<String, String>) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gid,
                    GPF.edits to edits.map { (traitId, text) ->
                        mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to traitId, GE.data to mapOf("text" to text))
                    },
                ),
            ),
        ),
    )

    fun approve(gid: String, workflowId: String, taskId: String, stepId: String? = null) = reviewer.postData(
        GEP.workflowApprove,
        buildMap {
            put(GDF.gedraId, gid); put(GDF.workflowId, workflowId); put(GDF.taskId, taskId)
            stepId?.let { put(GDF.stepId, it) }
        },
    )

    fun reverse(gid: String, workflowId: String, taskId: String, stepId: String? = null) = admin.postData(
        GEP.workflowReverseApproval,
        buildMap {
            put(GDF.gedraId, gid); put(GDF.workflowId, workflowId); put(GDF.taskId, taskId)
            stepId?.let { put(GDF.stepId, it) }
            put(GDF.reason, "Not yet.")
        },
    )

    fun engage(gid: String, workflowId: String, engaged: Boolean = true) =
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId, WFS.engaged to engaged))

    /**
     * A form with notes and an extra, engaged with both workflows, its notes approved and its release set; then, as far as
     * [upTo] says, the sign-off's steps and the publishing.
     */
    fun form(upTo: String = "p"): String {
        val entries = listOf(entry("notes", "Ready."), entry("extra", "Ready."))
        val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        engage(gid, review)
        engage(gid, publish)
        approve(gid, review, "a")
        admin.postData(GEP.patch, patch(gid, "release" to "Out now."))
        if (upTo == "a") return gid
        approve(gid, review, "b", "look")
        if (upTo == "look") return gid
        approve(gid, review, "b", "sign")
        if (upTo == "sign") return gid
        approve(gid, publish, "p")
        return gid
    }

    fun traitsOf(gid: String): Set<String> =
        owner.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps()
            .mapNotNull { it[GE.traitId].toOptStr() }.toSet()

    fun states(gid: String): List<Map<String, Any?>> =
        fullAdmin.getItem(GEP.adminGedraState, mapOf(GDF.gedraId to gid))[GDF.states].toJsonListOfMaps()

    fun approvalKeys(gid: String, workflowId: String) = states(gid)
        .asSequence()
        .filter { it[GE.traitId] == WFS.workflowApproval }.map { it[GE.data].toJsonMapOrEmpty() }
        .filter { it[WFD.workflowId] == workflowId }
        .map { a -> a[WFS.stepId].toOptStr().takeIf { it != a[WFS.taskId] }?.let { "${a[WFS.taskId]}.$it" } ?: a[WFS.taskId] }
        .toSet()

    fun events(gid: String, workflowId: String) = states(gid)
        .single { it[GE.traitId] == WFS.workflowEngagement && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId] == workflowId }
        .let { it[GE.data].toJsonMapOrEmpty()[WFS.events].toJsonListOfMaps() }

    /** Each reversal on [workflowId]'s trail: what it reversed, and what that removed. */
    fun reversals(gid: String, workflowId: String) = events(gid, workflowId)
        .filter { it[WFS.kind] == WFS.approvalReversedEvent }
        .map { it[WFS.note] to it[WFS.removedTraits] }

    fun cta(gid: String) = states(gid)
        .single { it[GE.traitId] == WFS.workflowState && it[GE.data].toJsonMapOrEmpty()[WFD.workflowId] == review }
        .let { it[GE.data].toJsonMapOrEmpty()[WFS.ctaTask] }

    val everything = setOf("notes", "release", "extra")

    "reversing an approval removes its traits and those of the later ones, and reverses what showed them" {
        val gid = form()
        traitsOf(gid) shouldBe everything
        // Said beforehand, on the step an administrator may reverse.
        val step = admin.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to review))[WFD.tasks].toJsonListOfMaps()
            .single { it[WFD.id] == "a" }[WVF.approval].toJsonMapOrEmpty()[WVF.steps].toJsonListOfMaps().single()
        step[WVF.removes] shouldBe listOf("Release", "Extra")
        step[WVF.alsoReverses] shouldBe listOf(mapOf(WVF.approvalName to "Publish it", WFD.label to publish))

        reverse(gid, review, "a")

        traitsOf(gid) shouldBe setOf("notes")
        approvalKeys(gid, review) shouldBe emptySet()
        // Each approval records what went with it, on its first step reversed.
        reversals(gid, review) shouldBe listOf("a" to listOf("release"), "b.look" to listOf("extra"), "b.sign" to null)
        // The publishing showed the release, so it goes too, as an edit of the release takes it.
        approvalKeys(gid, publish) shouldBe emptySet()
        events(gid, publish).last().let {
            it[WFS.kind] shouldBe WFS.approvalReversedEvent
            it[WFS.editedTraits] shouldBe listOf("release")
            it[WFS.by] shouldBe admin.userId
        }
        // The release is to be done again, and approving again does not bring it back.
        approve(gid, review, "a")
        cta(gid) shouldBe "rel"
        traitsOf(gid) shouldBe setOf("notes")
    }

    "an approval in steps removes its traits only when it was whole, and one without the key removes nothing" {
        val signed = form(upTo = "sign")
        reverse(signed, review, "b", "sign")
        traitsOf(signed) shouldBe setOf("notes", "release")
        approvalKeys(signed, review) shouldBe setOf("a", "b.look")
        reversals(signed, review) shouldBe listOf("b.sign" to listOf("extra"))

        val looked = form(upTo = "look")
        reverse(looked, review, "b", "look")
        traitsOf(looked) shouldBe everything

        val published = form()
        reverse(published, publish, "p")
        traitsOf(published) shouldBe everything
        reversals(published, publish) shouldBe listOf("p" to null)
    }

    /** What [user] is told a save would reverse, as the locks answer or [workflowId]'s view lists it: trait, approval, removes. */
    fun editReverses(user: TestUser, gid: String, workflowId: String? = null): List<List<Any?>> {
        val answer = if (workflowId == null) {
            user.getData(GEP.formDocLocks, mapOf(GDF.gedraId to gid))
        } else {
            user.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))
        }
        return answer[WVF.editReverses].toJsonListOfMaps().map { listOf(it[WFD.traitId], it[WVF.approvalName], it[WVF.removes]) }
    }

    val notesReverse = listOf(
        listOf("notes", "Notes approval", listOf("Release")),
        listOf("notes", "Sign it off", listOf("Extra")),
        listOf("notes", "Publish it", null),
    )

    "an edit that reverses an approval removes its traits in its own write, whoever saves, whatever the lock says" {
        val gid = form()
        // Said beforehand, where the notes are edited. The publishing shows the release too, so a change to it reverses
        // that alone, for an administrator, who may write it.
        editReverses(admin, gid) shouldBe notesReverse + listOf(listOf("release", "Publish it", null))
        // The owner may not write the release, which is locked to an administrator's task; the edit removes it all the same.
        owner.postData(GEP.patch, patch(gid, "notes" to "Corrected."))
        traitsOf(gid) shouldBe setOf("notes")
        reversals(gid, review) shouldBe listOf("a" to listOf("release"), "b.look" to listOf("extra"), "b.sign" to null)
        events(gid, review).last()[WFS.by] shouldBe owner.userId
        approvalKeys(gid, publish) shouldBe emptySet()

        // An edit that writes the release too ends with it removed.
        val both = form()
        val outcomes = admin.postItems(GEP.patch, patch(both, "notes" to "Corrected.", "release" to "Later."))
            .single()[GPF.outcomes].toJsonListOfMaps().associate { it[GE.traitId] to it[GPF.applied] }
        outcomes shouldBe mapOf("notes" to true, "release" to true)
        traitsOf(both) shouldBe setOf("notes")
    }

    "what an edit would reverse is listed only for the traits the caller may write now" {
        // Issue #2073: the release is locked to an administrator's task, so the owner, whose patch of it the lock refuses,
        // is told nothing about it, on the locks answer or a workflow's view; an administrator, who may write it, is.
        val gid = form()
        for (workflowId in listOf(null, review, publish)) {
            editReverses(owner, gid, workflowId) shouldBe notesReverse
            editReverses(admin, gid, workflowId) shouldBe notesReverse + listOf(listOf("release", "Publish it", null))
        }
    }

    "nor for a trait whose write rule does not hold, and for nothing on a form kept from the caller" {
        // Issue #2073, on a client of its own: the check approves the note and the memo, and the memo is written only once
        // the form is opened, which nothing here does. A note that says "yes" keeps the form to its owner.
        val own = "rw2073"
        write(cxt, gedraConfig(cxt, "${own}cfg", clientNamespace(own), own) {
            defineClient(clientDef(own))
            cfact("opened", "Check", "The form was opened for a memo.", scope = CScope.form)
            cfact("keptClosed", "Check", "The note asks to be kept to its owner.", scope = CScope.engagement)
            cfact("checked", "Check", "The note was checked.", scope = CScope.engagement)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "Notes.") {
                property("text", "The notes.")
                property("kept", "Whether it is kept to its owner: yes or no.")
            }
            trait(
                "MemoEntry", "memo", setOf(GedraDataType.formDoc), "A memo.",
                writeWhen = "opened", writeMessage = "The memo is written once the form is opened.",
            ) { property("text", "The memo.") }
            workflow("check", WfEntry.normal) {
                function(computeCFactsFromData { trait = "note"; valuePath = "kept"; map("yes", "keptClosed") })
                formFact(WSC.ownerOnly, "keptClosed")
                task("write", "Write the note") { trait("note") }
                task("ok", "Check it") {
                    approval("checked", "Check the note.", "Check", showTraits = listOf("note", "memo"), reverseOnEdit = true)
                    function(userHasLabel { label = "reviewer" })
                }
            }
        })
        GedraConfigReload.reloadClient(cxt, own)
        val writer = TestUser.create(cxt, "owner@$own.test", userClient = own)
        val chief = TestUser.create(cxt, "admin@$own.test", level = ROLE.admin, userClient = own)
        val checker = TestUser.create(cxt, "reviewer@$own.test", capabilities = listOf(ROLE.editor), userClient = own)
        val editor = TestUser.create(cxt, "editor@$own.test", capabilities = listOf(ROLE.editor), userClient = own)
        chief.postData(UADEP.userSetLabels, mapOf(ADF.userId to checker.userId, ADF.labels to listOf("reviewer")))

        fun checkedForm(kept: String): String {
            val note = mapOf(GE.traitId to "note", GE.data to mapOf("text" to "Ready.", "kept" to kept))
            val gid = writer.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(note)))[GDF.gedraId].toOptStr()!!
            writer.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "check", WFS.engaged to true))
            checker.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to "check", GDF.taskId to "ok"))
            return gid
        }
        val noteOnly = listOf(listOf("note", "Check it", null))

        // The memo's rule holds for nobody, so nobody is told a change to it would reverse the check.
        val open = checkedForm(kept = "no")
        for (user in listOf(writer, chief, editor)) {
            editReverses(user, open) shouldBe noteOnly
            editReverses(user, open, "check") shouldBe noteOnly
        }
        // Kept to its owner: an editor who is neither the owner nor the check's reviewer is told nothing; the owner still is.
        val kept = checkedForm(kept = "yes")
        editReverses(editor, kept) shouldBe emptyList()
        editReverses(editor, kept, "check") shouldBe emptyList()
        editReverses(writer, kept) shouldBe noteOnly
    }

    "withdrawing the form removes the traits of each approval that was given" {
        val gid = form()
        engage(gid, review, engaged = false)
        traitsOf(gid) shouldBe setOf("notes")
        events(gid, review).last().let {
            it[WFS.kind] shouldBe WFS.disengagedEvent
            it[WFS.removedTraits] shouldBe listOf("release", "extra")
        }
        approvalKeys(gid, publish) shouldBe emptySet()

        // The sign-off never whole, only the release goes.
        val looked = form(upTo = "look")
        engage(looked, review, engaged = false)
        traitsOf(looked) shouldBe setOf("notes", "extra")

        // Engaging anew while engaged starts the approvals over, and so removes the same.
        val again = form(upTo = "a")
        engage(again, review)
        traitsOf(again) shouldBe setOf("notes", "extra")
        events(again, review).last()[WFS.removedTraits] shouldBe listOf("release")

        // Nothing given, nothing goes.
        val fresh = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("notes", "Ready."))))[GDF.gedraId].toOptStr()!!
        engage(fresh, review)
        engage(fresh, review, engaged = false)
        traitsOf(fresh) shouldBe setOf("notes")
        events(fresh, review).last()[WFS.removedTraits] shouldBe null
    }

    "an edit refused removes nothing" {
        val gid = form()
        // The owner may not write the release: the whole patch is refused, the approvals stand, and the release stays.
        owner.expectError(EXC.conflict, GEP.patch, patch(gid, "notes" to "Corrected.", "release" to "Mine."))
        traitsOf(gid) shouldBe everything
        approvalKeys(gid, review) shouldBe setOf("a", "b.look", "b.sign")
        approvalKeys(gid, publish) shouldBe setOf("p")
    }

    // --- the configuration checks ---

    fun with(id: String, aRemoves: List<String>, more: GedraConfigBuilder.() -> Unit = {}) =
        gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(clientDef(id))
            reviewAndPublish(aRemoves)
            more()
        }

    fun refusedReload(config: GedraConfig): String {
        write(cxt, config)
        return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, config.gedraId.client) }.message.orEmpty()
    }

    "a trait the client does not have is refused" {
        refusedReload(with("rmunknown", listOf("nosuch"))) shouldContain
            "removing the trait 'nosuch' (${WFD.removesTraits}), which client 'rmunknown' does not support"
    }

    "a trait core details requires is refused, in the workflow or for a form type" {
        fun GedraConfigBuilder.core(required: Boolean) = workflow("core", WfEntry.coreDetails) {
            task("details", "Details") {
                trait("extra", required = required)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        refusedReload(with("rmcore", listOf("extra")) { core(required = true) }) shouldContain
            "removes the trait 'extra' (${WFD.removesTraits}) when the approval is taken away, but workflow"
        val typed = with("rmtyped", listOf("extra")) {
            ftype("piece", "Piece", mayLeave = true) { trait("extra") }
            workflow("core", WfEntry.coreDetails) {
                task("details", "Details") {
                    trait(GT.ftype)
                    ftypeTraits = true
                    save("save", "Save", WfSaveKind.edit)
                }
            }
        }
        refusedReload(typed) shouldContain "requires it for the form type 'piece'"
        // Optional there, it may go.
        write(cxt, with("rmoptional", listOf("extra")) { core(required = false) })
        GedraConfigReload.reloadClient(cxt, "rmoptional")
    }

    "an approval whose own edit would remove the trait edited is refused, directly or through another" {
        // The notes approval reverses on an edit of the notes; removing them as well would lose the edit as it is saved.
        refusedReload(with("rmlost", listOf("notes"))) shouldContain
            "is reversed by an edit of the trait 'notes' it shows, and that reversal removes the trait (${WFD.removesTraits} of " +
            "approval task 'a' of workflow '$review'), so the edit would be lost"
        // Through another: an edit of the release reverses the publishing, which removes the notes, whose approval removes
        // the release.
        val around = with("rmaround", listOf("release")) {
            workflow("unpublish", WfEntry.normal) {
                task("u", "Unpublish it") {
                    approval(
                        "pApproved", "Take it down.", "Take down", showTraits = listOf("release"), reverseOnEdit = true,
                        removesTraits = listOf("notes"),
                    )
                    function(userHasLabel { label = "reviewer" })
                }
            }
        }
        refusedReload(around) shouldContain "so the edit would be lost"
    }

    "a form's type and a counter's field are refused" {
        val typed = with("rmftype", listOf(GT.ftype)) { ftype("piece", "Piece", mayLeave = true) { trait("notes") } }
        refusedReload(typed) shouldContain "a form's type is not removed that way"
        val counted = with("rmcounter", listOf("ticket")) {
            counter("ticket", "TK-", digits = 3)
            trait("TicketEntry", "ticket", setOf(GedraDataType.formDoc), "A ticket.") {
                property("ticketNo", "The ticket's id.") { counter = "ticket" }
            }
        }
        refusedReload(counted) shouldContain "a counter fills its field 'ticketNo'"
    }

    "where configuration is forgiven, a workflow removing a form's type is dropped, not kept to fail" {
        val warn = TestInstances.storedConfigWarn("approvalRemovalWarn")
        val id = "rmforgiven"
        val config = gedraConfig(warn, "${id}cfg", clientNamespace(id), id) {
            defineClient(clientDef(id))
            reviewAndPublish(listOf("release", GT.ftype))
            ftype("piece", "Piece", mayLeave = false) { trait("notes") }
        }
        write(warn, config)
        GedraConfigReload.reloadClient(warn, id).issues.single().let {
            it.elementKind shouldBe GCEL.workflow
            it.message shouldContain "a form's type is not removed that way"
        }
        WorkflowService.get(warn).forClient(id).workflows.keys shouldBe setOf(publish)
    }

    "a removal refused leaves the act undone: a reversal, an edit, and a withdrawal" {
        // Its own instance (issue #1075): a write hook only this test registers, which refuses removing the release.
        val own = Startup.mkTestBootCxt("removalRefused", "removalRefused2067", additionalComponents = listOf(RefuseRemovalComponent()))
        val id = RefuseRemovalComponent.client
        write(own, gedraConfig(own, "${id}cfg", clientNamespace(id), id) { defineClient(clientDef(id)); reviewAndPublish() })
        GedraConfigReload.reloadClient(own, id)
        val user = TestUser.create(own, "owner@$id.test", userClient = id)
        val chief = TestUser.create(own, "admin@$id.test", level = ROLE.admin, userClient = id)
        chief.postData(UADEP.userSetLabels, mapOf(ADF.userId to chief.userId, ADF.labels to listOf("reviewer")))
        val gid = user.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("notes", "Ready."))))[GDF.gedraId].toOptStr()!!
        user.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to review))
        chief.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to review, GDF.taskId to "a"))
        chief.postData(GEP.patch, patch(gid, "release" to "Out now."))
        val full = TestUser.createFullAdmin(own, "full@$id.test")
        fun unchanged() {
            user.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps().map { it[GE.traitId] }.toSet() shouldBe
                setOf("notes", "release")
            full.getItem(GEP.adminGedraState, mapOf(GDF.gedraId to gid))[GDF.states].toJsonListOfMaps()
                .count { it[GE.traitId] == WFS.workflowApproval } shouldBe 1
        }
        val reversal = mapOf(GDF.gedraId to gid, GDF.workflowId to review, GDF.taskId to "a", GDF.reason to "Not yet.")
        chief.expectError(EXC.badInput, GEP.workflowReverseApproval, reversal)[EP.errorMessage].toOptStr().orEmpty() shouldContain
            RefuseRemovalComponent.refusal
        unchanged()
        user.expectError(EXC.badInput, GEP.patch, patch(gid, "notes" to "Corrected."))
        unchanged()
        user.expectError(EXC.badInput, GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to review, WFS.engaged to false))
        unchanged()
    }

    "a removal in source configuration is held to the same, as the node boots" {
        val failure = shouldThrow<KdrException> {
            // Its own instance (issue #1075): the boot itself is under test.
            Startup.mkTestBootCxt("srcRemoval", "sourceRemoval2067", additionalComponents = listOf(SourceRemovalComponent()))
        }
        failure.fullMessage() shouldContain "removes the trait 'notes' (${WFD.removesTraits}) when the approval is taken away"
    }
})

/** A client declared in code whose approval removes a trait its core details require (issue #2067). */
private class SourceRemovalComponent : ComponentDefinition {
    override val providerName: String = "sourceRemoval"
    override val ownerRoot: String = "srcrm"
    override fun isLoaded(cxt: KdrCxt): Boolean = true
    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "srcremovalcfg", clientNamespace("srcremoval"), "srcremoval") {
            defineClient(
                ClientDef(
                    clientId = "srcremoval", name = "Source", usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            cfact("approved", "Review", "The notes were approved.", scope = CScope.engagement)
            trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "Notes.") { property("text", "The notes.") }
            workflow("core", WfEntry.coreDetails) {
                task("details", "Details") {
                    trait("notes")
                    save("save", "Save", WfSaveKind.edit)
                }
            }
            workflow("review", WfEntry.normal) {
                task("a", "Approve") {
                    approval("approved", "Approve.", "Approve", removesTraits = listOf("notes"))
                    function(userHasLabel { label = "reviewer" })
                }
            }
        },
    )
}

/** A write hook that refuses removing the release from a form of [client] (issue #2067), to show the act is undone with it. */
private class RefuseRemovalComponent : ComponentDefinition {
    override val providerName: String = "refuseRemoval"
    override val ownerRoot: String = "rfrm"
    override fun isLoaded(cxt: KdrCxt): Boolean = true
    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addWriteHook { _, write ->
            if (write.row.client == client && "release" in write.removedTraits) throw KdrException.mkInput(refusal)
        }
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val client = "rmrefused"
        const val refusal = "The release may not be removed here."
    }
}
