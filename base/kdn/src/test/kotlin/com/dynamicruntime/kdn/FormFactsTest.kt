package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.gedraConfigToEntries
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfEventType
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.givenCScope
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * A step that waits on another workflow (issue #2088). Over a client of its own, a `check` workflow works out its own fact
 * `checkDone` from what a reviewer records, and a form-fact rule gives the form the client's fact `checked` from it. An
 * `act` workflow's step asks for `checked` in its save rule and its display, and a `sign` workflow's approval in its
 * approve rule: every rule of a task sees the facts the form's state holds. The view, the save, the approval, and the steps
 * waiting on a caller agree.
 *
 * And the scopes the facts are declared with, checked at both ends as the client loads: what gives a fact gives one of its
 * own scope, and a test names only facts of the scopes its place sees. Refused at a stored load in a unit test, and by
 * the write's trial.
 */
class FormFactsTest : StringSpec({
    val cxt = TestInstances.default("formFacts")
    val client = "formfacts2088"
    val svc = GedraConfigService.get(cxt)

    fun clientDef(id: String) = ClientDef(
        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
    )

    /** The `check` workflow: a reviewer records whether the form is fine, and a yes gives the form `checked`. */
    fun GedraConfigBuilder.checking() {
        cfact("checkDone", "Check", "The check found the form fine.", scope = CScope.engagement)
        cfact("checked", "Check", "The form is checked.", scope = CScope.form)
        trait("CheckEntry", "chk", setOf(GedraDataType.formDoc), "The check.") {
            property("ok", "Whether the form is fine.") {
                option("yes")
                option("no")
            }
        }
        workflow("check", WfEntry.normal) {
            task("look", "Check it") {
                trait("chk")
                save("saveChk", "Save", WfSaveKind.edit)
                function(userHasLabel { label = "reviewer" })
                saveWhen(WFC.reviewer)
            }
            function(computeCFactsFromData {
                trait = "chk"
                valuePath = "ok"
                map("yes", "checkDone")
            })
            formFact("checked", "checkDone")
            lock("chk", writableVia = "look")
        }
    }

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(clientDef(client))
        checking()
        cfact("signed", "Sign", "The form is signed.", scope = CScope.engagement)
        trait("ActEntry", "act", setOf(GedraDataType.formDoc), "What was done.") { property("text", "What was done.") }
        workflow("act", WfEntry.normal) {
            task("record", "Record it") {
                keyword(CTAK.review)
                trait("act")
                save("saveAct", "Save", WfSaveKind.edit)
                function(userHasLabel { label = "reviewer" })
                saveWhen("${WFC.reviewer},checked")
                display {
                    whenCfacts("~checked") {
                        text("The form is checked first.")
                        disabled = true
                    }
                    otherwise { defaultRendering() }
                }
            }
            lock("act", writableVia = "record")
        }
        workflow("sign", WfEntry.normal) {
            task("approve", "Sign it") {
                approval("signed", "Sign it.", "Sign", approveWhen = "${WFC.reviewer},checked")
                function(userHasLabel { label = "reviewer" })
            }
        }
    }
    svc.writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20881L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun form(): String = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to emptyList<Any>()))[GDF.gedraId].toOptStr()!!.also { gid ->
        for (w in listOf("check", "act", "sign")) owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to w))
    }
    fun task(gid: String, workflowId: String, taskId: String): Map<String, Any?> =
        reviewer.getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to workflowId))[WFD.tasks]
            .toJsonListOfMaps().single { it[WFD.id] == taskId }
    fun saveBody(gid: String, workflowId: String, taskId: String, saveId: String, traitId: String, data: Map<String, Any?>) = mapOf(
        WFD.workflowId to workflowId, GDF.taskId to taskId, GDF.saveId to saveId, GDF.gedraId to gid,
        GDF.entries to listOf(mapOf(GE.traitId to traitId, GE.data to data)),
    )
    fun act(gid: String) = saveBody(gid, "act", "record", "saveAct", "act", mapOf("text" to "Done."))
    fun check(gid: String, ok: String) = saveBody(gid, "check", "look", "saveChk", "chk", mapOf("ok" to ok))
    fun sign(gid: String) = mapOf(GDF.gedraId to gid, GDF.workflowId to "sign", GDF.taskId to "approve")
    /** The workflows whose step on [gid] waits on the reviewer: what Waiting on you lists. */
    fun turns(gid: String): List<String> = reviewer.getItems(GEP.formDocs, mapOf(GDF.needsMe to true))
        .singleOrNull { it[GDF.gedraId] == gid }?.get(GDF.waitingSteps).toJsonListOfMaps().map { it[WFD.workflowId].toOptStr()!! }
    val chief = TestUser.createFullAdmin(cxt, "chief@formfacts2088.test")
    /** The form's own facts, as its state holds them. */
    fun formCfacts(gid: String): List<String> =
        chief.getItem(GEP.adminGedraState, mapOf(GDF.gedraId to gid))[GDF.states].toJsonListOfMaps()
            .filter { it[GE.traitId] == GT.cfacts }.flatMap { it[GE.data].toJsonMapOrEmpty()[GT.facts].toJsonListOfStrings() }

    "a step waits on a fact another workflow gives the form, in the view, the save, the approval, and Waiting on you" {
        val gid = form()
        task(gid, "act", "record").let {
            it[WVF.canSave] shouldBe false
            it.toString() shouldContain "The form is checked first."
        }
        reviewer.expectError(EXC.notAuthorized, GEP.workflowSave, act(gid))
        task(gid, "sign", "approve")[WVF.canApprove] shouldBe false
        reviewer.expectError(EXC.notAuthorized, GEP.workflowApprove, sign(gid))
        turns(gid) shouldNotContain "act"
        turns(gid) shouldNotContain "sign"
        // A check that finds a fault gives the form nothing.
        reviewer.postData(GEP.workflowSave, check(gid, "no"))
        task(gid, "act", "record")[WVF.canSave] shouldBe false
        // One that finds the form fine gives it `checked`, and every step that waits on it opens.
        reviewer.postData(GEP.workflowSave, check(gid, "yes"))
        task(gid, "act", "record").let {
            it[WVF.canSave] shouldBe true
            it.toString() shouldNotContain "The form is checked first."
        }
        task(gid, "sign", "approve")[WVF.canApprove] shouldBe true
        turns(gid) shouldContain "act"
        turns(gid) shouldContain "sign"
        reviewer.postData(GEP.workflowSave, act(gid))
        reviewer.postData(GEP.workflowApprove, sign(gid))
        // A fact only the check workflow's own rules see is not the form's.
        formCfacts(gid) shouldContain "checked"
        formCfacts(gid) shouldNotContain "checkDone"
    }

    /** A client [id] of its own, the check workflow and what [build] adds; stored, then reloaded, refusing what it finds. */
    fun stored(id: String, build: GedraConfigBuilder.() -> Unit): GedraConfig =
        gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(clientDef(id))
            checking()
            build()
        }
    fun refusal(id: String, build: GedraConfigBuilder.() -> Unit): String {
        svc.writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 20882L }, stored(id, build))
        return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty()
    }

    "what gives a fact gives one of its own scope" {
        // An approval is given in its workflow, so its fact is about the form in that workflow.
        refusal("ffapproval2088") {
            cfact("signedOff", "Sign", "Signed.", scope = CScope.form)
            workflow("sign", WfEntry.normal) {
                task("approve", "Sign it") {
                    approval("signedOff", "Sign it.", "Sign")
                    function(userHasLabel { label = "reviewer" })
                }
            }
        } shouldContain "gives 'signedOff' by an approval, which is about a form's engagement in one workflow, but the fact is " +
            "declared about a form (scope 'form'). Declare it with the scope 'engagement'"
        // A form-fact rule gives the form a fact about it.
        refusal("ffrule2088") {
            cfact("ruled", "Check", "Ruled.", scope = CScope.engagement)
            workflow("rule", WfEntry.normal) {
                task("t", "T") { trait("chk"); save("s", "S", WfSaveKind.edit) }
                formFact("ruled", "checked")
            }
        } shouldContain "gives 'ruled' by a form-fact rule"
        // A function that judges the person looking gives a fact about a task.
        refusal("fflabel2088") {
            cfact("isReviewerHere", "Check", "A reviewer.", scope = CScope.engagement)
            workflow("look2", WfEntry.normal) {
                task("t", "T") {
                    trait("chk")
                    save("s", "S", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer"; cfact = "isReviewerHere" })
                }
            }
        } shouldContain "Declare it with the scope 'task'"
    }

    "a test names only facts its place sees" {
        // An eligibility test is about the form alone: a workflow's own fact is never there.
        refusal("ffelig2088") {
            workflow("later", WfEntry.normal) {
                eligibility("afterCheck", "checkDone", "The check comes first.")
                task("t", "T") { trait("chk"); save("s", "S", WfSaveKind.edit) }
            }
        } shouldContain "has an eligibility test 'afterCheck' that names 'checkDone' (about a form's engagement in one " +
            "workflow), which an eligibility test never sees"
        // A lock's override is about whoever writes.
        refusal("fflock2088") {
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "Text.") }
            workflow("locked", WfEntry.normal) {
                task("t", "T") {
                    trait("note")
                    save("s", "S", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer" })
                    saveWhen(WFC.reviewer)
                }
                lock("note", writableVia = "t", overrideWhen = "checked")
            }
        } shouldContain "a lock's override never sees"
        // A read rule is judged outside any task, so a fact about a task is never there, even one nothing gives yet.
        refusal("ffread2088") {
            cfact("isHandling", "Check", "The person looking handles the form.", scope = CScope.task)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = "isHandling") { property("text", "Text.") }
        } shouldContain "has a readWhen that names 'isHandling' (about a task, as it is shown to the person looking), which " +
            "a trait's readWhen never sees"
        // It sees the caller's, an engagement's, and the form's: a clean load.
        val readId = "ffreadok2088"
        svc.writeConfig(
            cxt.mkSubContext("setup", readId).also { it.userId = 20882L },
            stored(readId) {
                cfact("isLead", "Check", "The caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
                trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = "isLead|checkDone|checked") {
                    property("text", "Text.")
                }
            },
        )
        GedraConfigReload.reloadClient(cxt, readId).issues shouldBe emptyList()
    }

    "a write whose facts are out of scope is refused by its trial" {
        val id = "ffwrite2088"
        val bad = stored(id) {
            workflow("later", WfEntry.normal) {
                eligibility("afterCheck", "checkDone", "The check comes first.")
                task("t", "T") { trait("chk"); save("s", "S", WfSaveKind.edit) }
            }
        }
        val body = mapOf(
            CFEP.client to id, CFEP.name to bad.name, CFEP.namespaceField to bad.namespace, CFEP.slots to gedraConfigToEntries(bad),
        )
        chief.expectError(EXC.badInput, ACEP.bundleWrite, body)[EP.errorMessage].toString() shouldContain
            "which an eligibility test never sees"
    }

    "a workflow's functions give facts about the engagement, the form, or the person looking, by where they run" {
        givenCScope(WfEventType.cfactCalc, WfEntry.normal) shouldBe CScope.engagement
        givenCScope(WfEventType.cfactCalc, WfEntry.coreDetails) shouldBe CScope.form
        // A creation workflow's are never worked out, so the check holds them to nothing.
        givenCScope(WfEventType.cfactCalc, WfEntry.creation) shouldBe null
        givenCScope(WfEventType.viewerCfacts, WfEntry.normal) shouldBe CScope.task
        givenCScope(WfEventType.ctaFilter, WfEntry.normal) shouldBe CScope.task
    }
})
