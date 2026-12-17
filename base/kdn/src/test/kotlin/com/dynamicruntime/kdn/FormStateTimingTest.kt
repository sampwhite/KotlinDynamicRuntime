package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataRow
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.computeCFactsFromData
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * When a form's state is worked out, beside the computed values it is worked out from (issue #2141). A purchase's `size` is
 * computed from its amount, a fact about the form follows the size, and a trait may be written only while that fact holds;
 * one workflow approves the purchase, and another locks it. The stories here are told in
 * `docs/design/gedra/value-timing.md`. Each has a client of its own on the shared instance.
 */
class FormStateTimingTest : StringSpec({
    val cxt = TestInstances.default("formStateTiming2141")
    val says = "A large purchase is justified, and a small one is not."

    /** Writes [client]'s configuration, in which a purchase is large when its amount is over [limit], and makes it live. */
    fun write(client: String, limit: Int) {
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            cfact("isLarge", "Purchases", "The purchase is a large one.", scope = CScope.form)
            cfact("checked", "Purchases", "The purchase was checked.", scope = CScope.engagement)
            trait("TitleEntry", "title", setOf(GedraDataType.formDoc), "What the purchase is.") {
                property("text", "The title.")
                property("heading", "The title as the list shows it, marked with the limit.") { derived = true }
                onWrite(computeValue("heading", "text ~ ' ($limit)'"))
            }
            trait("SpendEntry", "spend", setOf(GedraDataType.formDoc), "A purchase.") {
                property("amount", "How much.") { type = SCT.integer }
                property("size", "Large or small; computed.") { derived = true }
                onWrite(computeValue("size", "amount > $limit ? 'large' : 'small'"))
            }
            trait(
                "ReasonEntry", "reason", setOf(GedraDataType.formDoc), "Why a large purchase is needed.",
                writeWhen = "isLarge", writeMessage = says,
            ) { property("text", "The reason.") }
            workflow("details", WfEntry.coreDetails) {
                function(computeCFactsFromData { trait = "spend"; valuePath = "size"; map("large", "isLarge") })
                task("all", "The purchase") {
                    for (t in listOf("title", "spend", "reason")) trait(t, required = false)
                    save("save", "Save", WfSaveKind.edit)
                }
            }
            // Its approval shows the purchase, and is taken back when somebody changes it.
            workflow("check", WfEntry.normal) {
                task("buy", "The purchase") { trait("spend") }
                task("approve", "Check it") {
                    approval("checked", "Check the purchase.", "Checked", reverseOnEdit = true)
                    function(userHasLabel { label = "reviewer" })
                }
            }
            // While a form is in it, only a reviewer changes the purchase.
            workflow("audit", WfEntry.normal) {
                task("look", "Look it over") {
                    trait("spend")
                    function(userHasLabel { label = "reviewer" })
                    saveWhen(WFC.reviewer)
                    save("save", "Save", WfSaveKind.edit)
                }
                lock("spend", writableVia = "look")
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 21410L }, config)
        GedraConfigReload.reloadClient(cxt, client)
    }

    fun edit(traitId: String, vararg data: Pair<String, Any?>) =
        mapOf(GED.action to GedraEditAction.addOrMerge.name, GE.traitId to traitId, GE.data to mapOf(*data))

    /** A purchase of [amount] in a client of its own, where one over 100 is large, and the people who handle it. */
    class Purchase(val client: String, amount: Int) {
        init {
            write(client, limit = 100)
        }

        val buyer = TestUser.create(cxt, "buyer@$client.test", userClient = client)
        val reviewer = TestUser.create(cxt, "reviewer@$client.test", level = ROLE.admin, userClient = client).also {
            it.postData(UADEP.userSetLabels, mapOf(ADF.userId to it.userId, ADF.labels to listOf("reviewer")))
        }
        val id = buyer.postItem(
            GEP.formDocCreate,
            mapOf(
                GDF.entries to listOf(
                    mapOf(GE.traitId to "title", GE.data to mapOf("text" to "Desk")),
                    mapOf(GE.traitId to "spend", GE.data to mapOf("amount" to amount)),
                ),
            ),
        )[GDF.gedraId].toString()

        fun body(vararg edits: Map<String, Any?>) =
            mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(mapOf(GDF.gedraId to id, GPF.edits to edits.toList()))))

        fun save(vararg edits: Map<String, Any?>) {
            buyer.postData(GEP.patch, body(*edits))
        }

        fun value(traitId: String, field: String): Any? = buyer.getItem(GEP.formDoc, mapOf(GDF.gedraId to id))[GDF.entries]
            .toJsonListOfMaps().singleOrNull { it[GE.traitId] == traitId }?.get(GE.data).toJsonMapOrEmpty()[field]

        private fun states(traitId: String) = GedraDataService.get(cxt).readState(
            cxt.mkSubContext("read", client), row().gedraId, ReadScope.ofClient(client),
        ).filter { it[GE.traitId] == traitId }.map { it[GE.data].toJsonMapOrEmpty() }

        /** Whether the form's stored state says the purchase is large. */
        fun isLarge(): Boolean = states(GT.cfacts).any { "isLarge" in it[GT.facts].toJsonListOfStrings() }

        fun isChecked(): Boolean = states(WFS.workflowApproval).isNotEmpty()

        fun engage(workflowId: String, engaged: Boolean = true) {
            buyer.postData(GEP.workflowEngage, mapOf(GDF.gedraId to id, WFD.workflowId to workflowId, WFS.engaged to engaged))
        }

        fun row(): GedraDataRow =
            GedraDataService.get(cxt).queryGedra(cxt, id, GedraDataType.formDoc, ReadScope.unrestricted)!!

        /** What the nightly run does to each form. */
        fun recompute() {
            GedraDataService.get(cxt).recomputeDerivedState(cxt, row())
        }
    }

    // A buyer raises a small purchase to a large one. The save works out the new size, and then, from the size, the fact that
    // the purchase is large, before it answers. So whatever reads either next sees both as they now are.
    "a fact worked out from a computed value follows the save that changes it" {
        val p = Purchase("statetiming2141a", amount = 5)
        (p.value("spend", "size") to p.isLarge()) shouldBe ("small" to false)
        p.save(edit("spend", "amount" to 500))
        (p.value("spend", "size") to p.isLarge()) shouldBe ("large" to true)
        p.save(edit("spend", "amount" to 6))
        (p.value("spend", "size") to p.isLarge()) shouldBe ("small" to false)
    }

    // Only a large purchase may be given a reason. A buyer sends the new amount and the reason in one request. The rule is asked
    // of the form as it stood before the request, when the purchase was small, so all of it is refused. Sent one after the
    // other, both are saved. A rule judged by what the request itself brings would let anyone satisfy it for themselves.
    "a save cannot make a fact true and rely on it" {
        val p = Purchase("statetiming2141b", amount = 5)
        val reason = edit("reason", "text" to "It has to last.")
        p.buyer.expectError(EXC.conflict, GEP.patch, p.body(edit("spend", "amount" to 500), reason))[EP.errorMessage] shouldBe says
        p.value("spend", "amount") shouldBe 5L
        p.save(edit("spend", "amount" to 500))
        p.save(reason)
        p.value("reason", "text") shouldBe "It has to last."
    }

    // The limit for a large purchase is raised, so a stored purchase of 500 is no longer large. Nothing about the form moves at
    // that moment. A save of the title works out the title's own computed value again, and leaves the purchase's, since
    // nobody saved that entry; the fact, worked out from the stored size, stays too. The recompute corrects the size first
    // and the fact from it.
    "a corrected formula reaches the figure, and the fact that follows it, at the recompute" {
        val p = Purchase("statetiming2141c", amount = 500)
        write(p.client, limit = 1000)
        p.save(edit("title", "text" to "Big desk"))
        p.value("title", "heading") shouldBe "Big desk (1000)"
        (p.value("spend", "size") to p.isLarge()) shouldBe ("large" to true)
        p.recompute()
        (p.value("spend", "size") to p.isLarge()) shouldBe ("small" to false)
    }

    // A reviewer has checked a purchase, and the check is taken back when somebody changes the purchase. Then the limit is
    // raised, and the recompute corrects the size that the reviewer saw. Nobody changed an answer, so the check stands. It is the
    // next change to the amount that takes it back.
    "an approval stands when the recompute corrects a figure it approved" {
        val p = Purchase("statetiming2141d", amount = 500)
        p.engage("check")
        p.reviewer.postData(GEP.workflowApprove, mapOf(GDF.gedraId to p.id, GDF.workflowId to "check", GDF.taskId to "approve"))
        p.isChecked() shouldBe true
        write(p.client, limit = 1000)
        p.recompute()
        (p.value("spend", "size") to p.isChecked()) shouldBe ("small" to true)
        p.save(edit("spend", "amount" to 501))
        p.isChecked() shouldBe false
    }

    // A workflow has locked the purchase when the limit is raised. The recompute corrects the title, which nothing holds, and
    // leaves the purchase as it was while people are looking it over. The form then counts as up to date. Once it leaves the
    // workflow it counts as out of date again, so the next recompute corrects the purchase too, and the fact that follows it.
    // (An entry held by its trait's write rule is left out in the same way: `TraitWriteRuleTest`.)
    "a recompute leaves a locked entry's computed value as it was until the lock is gone, and refreshes the others" {
        val p = Purchase("statetiming2141e", amount = 500)
        p.engage("audit")
        p.buyer.expectError(EXC.conflict, GEP.patch, p.body(edit("spend", "amount" to 6))).toString() shouldContain "locked"
        write(p.client, limit = 1000)
        p.recompute()
        (p.value("title", "heading") to p.value("spend", "size")) shouldBe ("Desk (1000)" to "large")
        GedraDataService.get(cxt).computedDataCurrent(cxt, p.row()) shouldBe true
        p.engage("audit", engaged = false)
        GedraDataService.get(cxt).computedDataCurrent(cxt, p.row()) shouldBe false
        p.recompute()
        (p.value("spend", "size") to p.isLarge()) shouldBe ("small" to false)
        GedraDataService.get(cxt).computedDataCurrent(cxt, p.row()) shouldBe true
    }

    // The purchase is locked and its size is out of date, since the limit was raised. The buyer changes the title, and the page
    // sends the purchase back as it was read. The buyer changed nothing of it, so the title is saved and the purchase stays as it
    // was, out of date and all. Had they changed the amount as well, the save would have been refused, title and all.
    "a locked entry sent back as it was is no change, though its computed value is out of date" {
        val p = Purchase("statetiming2175", amount = 500)
        p.engage("audit")
        write(p.client, limit = 1000)
        p.save(edit("title", "text" to "Big desk"), edit("spend", "amount" to 500))
        (p.value("title", "heading") to p.value("spend", "size")) shouldBe ("Big desk (1000)" to "large")
        p.buyer.expectError(EXC.conflict, GEP.patch, p.body(edit("title", "text" to "Desk"), edit("spend", "amount" to 6)))
        p.value("title", "text") shouldBe "Big desk"
    }
})
