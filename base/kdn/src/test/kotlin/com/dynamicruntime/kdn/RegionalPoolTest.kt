package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.UserProfile
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.AssigneeChecks
import com.dynamicruntime.common.gedra.workflow.CtaPool
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WfApprovalStep
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.simulation.Simulations
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UserService
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A user field whose label is a template (issue #1937), `region-${region}`, and the pool of adjusters it makes: who may
 * be named follows the claim's region, at save and as the step is assigned, and with nobody assigned the step waits on
 * every adjuster of that region (a `poolFact`), rather than one rule case per region. Also the boot's check of such a
 * label against the labels the client suggests.
 */
class RegionalPoolTest : StringSpec({
    val cxt = TestInstances.default("regionalPool1937")
    val client = "pool1937"
    val regional = $$"region-${region}"

    fun config(id: String, suggested: List<String>, adjusterLabels: List<String> = listOf("adjuster", regional)) =
        gedraConfig(cxt, "${id}cfg", clientNamespace(id), id) {
            defineClient(
                ClientDef(
                    clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = suggested,
                ),
            )
            cfact("isAdjuster", "Claims", "The viewer adjusts claims.", scope = CScope.task)
            cfact("isAssignedAdjuster", "Claims", "The viewer is the claim's assigned adjuster.", scope = CScope.task)
            cfact("isRegionAdjuster", "Claims", "The viewer adjusts claims in the claim's region.", scope = CScope.task)
            cfact("signedOff", "Claims", "An adjuster of the claim signed it off.", scope = CScope.engagement)
            trait("HandlingEntry", "handling", setOf(GedraDataType.formDoc), "Where a claim is handled, and by whom.") {
                property("region", "The region that handles it.") {
                    option("northwest", "Northwest")
                    option("southwest", "Southwest")
                }
                property("adjuster", "Who adjusts it.") { user(*adjusterLabels.toTypedArray()) }
            }
            trait("AssessmentEntry", "assessment", setOf(GedraDataType.formDoc), "The adjuster's assessment.") {
                property("amount", "What the claim is worth.") { type = SCT.integer }
            }
            workflow("assess", WfEntry.normal) {
                label = "Assessment"
                task("assess", "Assess the claim") {
                    trait("assessment")
                    save("saveAssessment", "Save", WfSaveKind.edit)
                    saveWhen("isAdjuster|${CFACTS.hasAdminLevel}")
                    function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                    function(
                        ctaFilterByUser {
                            trait = "handling"
                            valuePath = "adjuster"
                            fact = "isAssignedAdjuster"
                            poolFact = "isRegionAdjuster"
                            filter = "isAssignedAdjuster|${CFACTS.hasAdminLevel}"
                            label = "Waiting on the assigned adjuster"
                            otherwise("isRegionAdjuster|${CFACTS.hasAdminLevel}", "Waiting on an adjuster of the claim's region")
                        },
                    )
                }
                lock("assessment", writableVia = "assess")
            }
            // An approval falling back to the region's pool as the assessment does.
            workflow("signoff", WfEntry.normal) {
                label = "Sign-off"
                task("approve", "Sign the claim off") {
                    val step = WfApprovalStep(
                        "adjuster", label = "Adjuster", prompt = "Sign the claim off.", button = "Sign off",
                        approveWhen = "isAdjuster|${CFACTS.hasAdminLevel}", waiting = "Waiting on an adjuster", cfact = null,
                    )
                    approvalSteps("signedOff", listOf(step))
                    function(userHasLabel { label = "adjuster"; cfact = "isAdjuster" })
                    function(
                        ctaFilterByUser {
                            trait = "handling"
                            valuePath = "adjuster"
                            fact = "isAssignedAdjuster"
                            poolFact = "isRegionAdjuster"
                            otherwise("isRegionAdjuster", "Waiting on an adjuster of the claim's region")
                        },
                    )
                }
            }
        }

    val allLabels = listOf("adjuster", "region-northwest", "region-southwest")

    fun store(id: String, suggested: List<String> = allLabels, adjusterLabels: List<String> = listOf("adjuster", regional)) {
        val config = config(id, suggested, adjusterLabels)
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", id).also { it.userId = 19371L }, config)
        GedraConfigReload.reloadClient(cxt, id)
    }
    store(client)

    fun adjuster(name: String, region: String, inClient: String = client): TestUser =
        TestUser.create(cxt, "$name@$inClient.test", capabilities = listOf(ROLE.editor), userClient = inClient, name = name).also {
            Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, it.userId)!!, listOf("adjuster", "region-$region"))
        }

    val nora = adjuster("Nora", "northwest")
    val ned = adjuster("Ned", "northwest")
    val sal = adjuster("Sal", "southwest")
    val manager = TestUser.create(cxt, "manager@$client.test", level = ROLE.admin, userClient = client, name = "Max Manager")

    fun handling(region: String?, adjuster: TestUser?): Map<String, Any?> = buildMap {
        region?.let { put("region", it) }
        adjuster?.let { put("adjuster", it.userId.toString()) }
    }

    /** A new claim, made by [by] (only an editor or administrator may name a user), engaged with [workflow]. */
    fun claim(region: String?, adjuster: TestUser? = null, workflow: String = "assess", by: TestUser = manager): String {
        val entries = listOf(mapOf(GE.traitId to "handling", GE.data to handling(region, adjuster)))
        val gid = by.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))[GDF.gedraId].toOptStr()!!
        by.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to workflow))
        return gid
    }

    /** A patch replacing the claim's handling entry. */
    fun rehandleBody(gid: String, region: String?, adjuster: TestUser?): Map<String, Any?> {
        val edit = mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "handling", GE.data to handling(region, adjuster))
        val target = mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit))
        return mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target)))
    }

    /** [manager]'s edit of the claim's handling entry. */
    fun rehandle(gid: String, region: String?, adjuster: TestUser?) {
        manager.postData(GEP.patch, rehandleBody(gid, region, adjuster))
    }

    fun waitingFor(user: TestUser): Set<String> =
        user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).mapTo(HashSet()) { it[GDF.gedraId].toOptStr()!! }

    fun stateOf(gid: String, workflow: String = "assess", by: TestUser = manager): Map<String, Any?> =
        by.getItems(GEP.formDocs, mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }[GDF.states]
            .toJsonListOfMaps().filter { it[GE.traitId] == WFS.workflowState }.map { it[GE.data].toJsonMapOrEmpty() }
            .single { it[WFD.workflowId] == workflow }

    "a templated label is worked out from the claim's region when an adjuster is named" {
        claim("northwest", nora)
        // An adjuster of another region does not hold the label the claim's region requires.
        manager.expectError(
            EXC.badInput, GEP.formDocCreate,
            mapOf(GDF.entries to listOf(mapOf(GE.traitId to "handling", GE.data to handling("northwest", sal)))),
        ).toString() shouldContain "does not hold 'region-northwest'"
        // Nor may anyone be named before the region is set: the label it requires cannot be worked out.
        manager.expectError(
            EXC.badInput, GEP.formDocCreate,
            mapOf(GDF.entries to listOf(mapOf(GE.traitId to "handling", GE.data to handling(null, nora)))),
        ).toString() shouldContain "depend on 'region'"
    }

    "with nobody assigned, the step waits on every adjuster of the claim's region" {
        val gid = claim("northwest")
        stateOf(gid).let {
            it.containsKey(WFS.ctaAssignee) shouldBe false
            it[WFS.ctaPoolFact] shouldBe "isRegionAdjuster"
            it[WFS.ctaPoolLabels] shouldBe listOf("adjuster", "region-northwest")
            it[WFS.ctaFilterRule] shouldBe "isRegionAdjuster|${CFACTS.hasAdminLevel}"
            // No selfAssign: nobody may take it from the pool (issue #1937), so it is not offered as one to take.
            it.containsKey(WFS.ctaPoolTakes) shouldBe false
        }
        nora.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).single { it[GDF.gedraId] == gid }[GDF.waitingSteps]
            .toJsonListOfMaps().single().containsKey(SWF.unassigned) shouldBe false
        waitingFor(nora).contains(gid) shouldBe true
        waitingFor(ned).contains(gid) shouldBe true
        waitingFor(sal).contains(gid) shouldBe false
        // The gate agrees: an adjuster of the region may save the assessment, one of another may not.
        val save = mapOf(
            WFD.workflowId to "assess", GDF.taskId to "assess", GDF.saveId to "saveAssessment", GDF.gedraId to gid,
            GDF.entries to listOf(mapOf(GE.traitId to "assessment", GE.data to mapOf("amount" to 400))),
        )
        sal.expectError(EXC.notAuthorized, GEP.workflowSave, save)
        ned.postData(GEP.workflowSave, save)
    }

    "once assigned, the step waits on its assignee alone, and on the region again once they leave it" {
        val gid = claim("northwest", nora)
        stateOf(gid)[WFS.ctaAssignee] shouldBe nora.userId
        waitingFor(nora).contains(gid) shouldBe true
        waitingFor(ned).contains(gid) shouldBe false
        // An assignee who moves to the southwest no longer qualifies, and the step falls back to the Northwest pool,
        // with no write to the claim.
        val ivy = adjuster("Ivy", "northwest")
        val claimOfIvy = claim("northwest", ivy)
        Simulations.setLabels(cxt, UserService.get(cxt).queryByUserId(cxt, ivy.userId)!!, listOf("adjuster", "region-southwest"))
        waitingFor(ivy).contains(claimOfIvy) shouldBe false
        waitingFor(ned).contains(claimOfIvy) shouldBe true
    }

    "a claim moved to another region waits on that region's adjusters, and may not keep an adjuster of the old one" {
        val gid = claim("northwest", ned)
        // The adjuster carried along now has to hold the new region's label, which Ned does not.
        manager.expectError(EXC.badInput, GEP.patch, rehandleBody(gid, "southwest", ned))
            .toString() shouldContain "does not hold 'region-southwest'"
        stateOf(gid)[WFS.ctaAssignee] shouldBe ned.userId
        rehandle(gid, "southwest", null)
        stateOf(gid).let {
            it.containsKey(WFS.ctaAssignee) shouldBe false
            it[WFS.ctaPoolLabels] shouldBe listOf("adjuster", "region-southwest")
        }
        waitingFor(sal).contains(gid) shouldBe true
        waitingFor(ned).contains(gid) shouldBe false
    }

    "an approval falls back to the region's pool as a save does" {
        val gid = claim("northwest", workflow = "signoff")
        stateOf(gid, "signoff")[WFS.ctaPoolFact] shouldBe "isRegionAdjuster"
        waitingFor(nora).contains(gid) shouldBe true
        waitingFor(sal).contains(gid) shouldBe false
        val approval = mapOf(GDF.gedraId to gid, GDF.workflowId to "signoff", GDF.taskId to "approve", GDF.stepId to "adjuster")
        sal.expectError(EXC.notAuthorized, GEP.workflowApprove, approval)
        nora.postData(GEP.workflowApprove, approval)
    }

    "a field requiring no labels pools every user of the client" {
        val open = "pool1937e"
        store(open, adjusterLabels = emptyList())
        val boss = TestUser.create(cxt, "manager@$open.test", level = ROLE.admin, userClient = open, name = "Bea Manager")
        val west = adjuster("Wes", "northwest", open)
        val south = adjuster("Sue", "southwest", open)
        val gid = claim("northwest", by = boss)
        stateOf(gid, by = boss).let {
            it[WFS.ctaPoolFact] shouldBe "isRegionAdjuster"
            it.containsKey(WFS.ctaPoolLabels) shouldBe false
        }
        fun waits(user: TestUser) = user.getItems(GEP.formDocs, mapOf(GDF.needsMe to true)).any { it[GDF.gedraId] == gid }
        waits(west) shouldBe true
        waits(south) shouldBe true
    }

    "a claim with no region yet has nobody in its pool" {
        val gid = claim(null)
        stateOf(gid).containsKey(WFS.ctaPoolFact) shouldBe false
        listOf(nora, ned, sal).filter { gid in waitingFor(it) } shouldContainExactly emptyList()
    }

    "the boot holds a templated label's every value to the labels the client suggests" {
        shouldThrow<KdrException> {
            store("pool1937b", suggested = listOf("adjuster", "region-northwest"))
        }.message shouldContain "[region-southwest] the client does not suggest"
        shouldThrow<KdrException> {
            store("pool1937c", adjusterLabels = listOf("adjuster", $$"region-${area}"))
        }.message shouldContain "reading 'area', which its trait has no field at"
        // A label as written is held to them too.
        shouldThrow<KdrException> {
            store("pool1937d", suggested = listOf("adjuster"), adjusterLabels = listOf("adjuster", "senior"))
        }.message shouldContain "[senior] the client does not suggest"
    }

    "only a user of the form's client is in its pool, whatever labels a user of another client holds" {
        val other = "pool1937e"
        store(other)
        val oto = adjuster("Oto", "northwest", inClient = other)
        fun checksAs(user: TestUser, userClient: String) = AssigneeChecks(
            cxt.mkSubContext("pool", userClient).also {
                it.userProfile =
                    UserProfile(authId = "pool-${user.userId}", userId = user.userId, client = userClient, roles = setOf(ROLE.user))
            },
        )
        val pool = CtaPool("isRegionAdjuster", listOf("adjuster", "region-northwest"))
        checksAs(nora, client).inPool(pool, client) shouldBe true
        // The same labels, spelled the same, in another client: no adjuster of this one.
        checksAs(oto, other).inPool(pool, client) shouldBe false
        checksAs(oto, other).inPool(pool, other) shouldBe true
    }
})
