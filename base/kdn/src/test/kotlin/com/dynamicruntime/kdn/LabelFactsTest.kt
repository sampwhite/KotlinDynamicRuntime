package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.gedraConfigToEntries
import com.dynamicruntime.common.gedra.reassembleGedraConfig
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfDefBuilder
import com.dynamicruntime.common.gedra.workflow.WfApprovalStep
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.home.menuItem
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.user.UserLabelDetail
import com.dynamicruntime.common.user.UserLabelUse
import com.dynamicruntime.common.user.UserLabelUseKind
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Cfacts given by a user label (issue #2076): a client's own cfact that names a label it suggests is present while the
 * caller holds the label, so a rule over the request's facts -- a form type's `setWhen`, a lock's `overrideWhen` -- can
 * test a label. Over the shared instance, a client per scenario.
 */
class LabelFactsTest : StringSpec({
    val cxt = TestInstances.default("labelFacts2076")
    val client = "labelfacts2076"

    fun clientDef(id: String, labels: List<String> = listOf("auditor", "reviewer")) = ClientDef(
        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = labels,
    )

    /**
     * An audit's findings, which only an auditor may file as one, and a review that locks a lead's question to an
     * administrator's task, which a reviewer may override.
     */
    fun GedraConfigBuilder.audits() {
        defineClient(clientDef(client))
        cfact("isAuditor", "People", "True when the caller holds the auditor label.", userLabel = "auditor", scope = CScope.caller)
        cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
        trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
        trait("FindingEntry", "finding", setOf(GedraDataType.formDoc), "What the audit found.") { property("text", "The finding.") }
        trait("SignatureEntry", "signature", setOf(GedraDataType.formDoc), "Who signed off.") { property("text", "The sign-off.") }
        ftype("lead", "Lead") {
            trait("ask")
            trait("signature")
        }
        ftype("audit", "Audit", setWhen = "isAuditor") { trait("finding") }
        workflow("make", WfEntry.creation) {
            task("start", "Start") {
                trait(GT.ftype)
                save("create", "Create", WfSaveKind.create)
            }
        }
        workflow("review", WfEntry.normal) {
            task("rev", "Review the ask") {
                trait("ask")
                save("save", "Save", WfSaveKind.edit)
                saveWhen(CFACTS.hasAdminLevel)
            }
            lock("ask", writableVia = "rev", overrideWhen = "isReviewer")
        }
        workflow("sign", WfEntry.normal) {
            task("signOff", "Sign off the ask") {
                trait("signature")
                save("sign", "Sign", WfSaveKind.edit)
                saveWhen("isReviewer")
            }
            lock("signature", writableVia = "signOff")
        }
    }

    fun write(on: KdrCxt, id: String, build: GedraConfigBuilder.() -> Unit) = GedraConfigService.get(on).writeConfig(
        on.mkSubContext("setup", id).also { it.userId = 20761L },
        gedraConfig(on, "${id}cfg", clientNamespace(id), id, build = build),
    )

    write(cxt, client) { audits() }
    GedraConfigReload.reloadClient(cxt, client)

    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val plain = TestUser.create(cxt, "plain@$client.test", userClient = client)
    val auditor = TestUser.create(cxt, "auditor@$client.test", userClient = client)
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to auditor.userId, ADF.labels to listOf("auditor")))
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun typed(type: String) = mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to type))
    fun entry(traitId: String, text: String) = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))
    fun body(vararg entries: Map<String, Any?>) = mapOf(GDF.entries to entries.toList())

    fun TestUser.make(vararg entries: Map<String, Any?>): String =
        postItem(GEP.formDocCreate, body(*entries))[GDF.gedraId].toOptStr()!!

    fun overrideAsk(gid: String, text: String) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gid,
                    GPF.edits to listOf(
                        mapOf(GED.action to GedraEditAction.addOrReplace.name) + entry("ask", text),
                    ),
                ),
            ),
        ),
        GPF.overrideReason to "The ask was reworded.",
    )

    "a label fact is the client's, and a fact about the request" {
        SchemaService.get(cxt).cfactsFor(client).requestNames shouldContain "isAuditor"
        SchemaService.get(cxt).cfactsFor(null).names shouldNotContain "isAuditor"
    }

    "a form type's setWhen tests a label" {
        auditor.make(typed("audit"), entry("finding", "A gap."))
        plain.expectError(EXC.notAuthorized, GEP.formDocCreate, body(typed("audit"), entry("finding", "A gap.")))
        // The ordinary type is anyone's.
        plain.make(typed("lead"), entry("ask", "A demo?"))
    }

    "a lock's overrideWhen tests a label" {
        fun lockedForm(owner: TestUser): String {
            val gid = owner.make(typed("lead"), entry("ask", "A demo?"))
            owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "review", WFS.engaged to true))
            return gid
        }
        fun mayOverride(user: TestUser, gid: String): Boolean? =
            user.getData(GEP.formDocLocks, mapOf(GDF.gedraId to gid))[WVF.lockedTraits].toJsonListOfMaps()
                .single { it[WFD.traitId] == "ask" }[WVF.canOverride] as? Boolean

        val theirs = lockedForm(reviewer)
        mayOverride(reviewer, theirs) shouldBe true
        reviewer.postData(GEP.patch, overrideAsk(theirs, "A longer demo?"))

        val plainOnes = lockedForm(plain)
        mayOverride(plain, plainOnes) shouldBe false
        plain.expectError(EXC.conflict, GEP.patch, overrideAsk(plainOnes, "A longer demo?"))
    }

    "a task's saveWhen tests a label" {
        fun signOff(owner: TestUser): Map<String, Any?> {
            val gid = owner.make(typed("lead"), entry("ask", "A demo?"))
            owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "sign"))
            return mapOf(
                WFD.workflowId to "sign", GDF.taskId to "signOff", GDF.saveId to "sign", GDF.gedraId to gid,
                GDF.entries to listOf(entry("signature", "Signed off.")),
            )
        }
        reviewer.postData(GEP.workflowSave, signOff(reviewer))
        plain.expectError(EXC.notAuthorized, GEP.workflowSave, signOff(plain))
    }

    "a label the client does not suggest is refused, and so is a write rule naming a label fact" {
        fun refused(id: String, build: GedraConfigBuilder.() -> Unit): String {
            write(cxt, id, build)
            return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty()
        }
        refused("labelfacts2076b") {
            defineClient(clientDef("labelfacts2076b"))
            cfact("isJudge", "People", "True when the caller holds the judge label.", userLabel = "judge", scope = CScope.caller)
        } shouldContain "does not suggest"
        // A write rule is about the form whoever writes, so a fact about the caller is not one it may name.
        refused("labelfacts2076c") {
            defineClient(clientDef("labelfacts2076c"))
            cfact("isAuditor", "People", "True when the caller holds the auditor label.", userLabel = "auditor", scope = CScope.caller)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", writeWhen = "isAuditor") {
                property("text", "The note.")
            }
        } shouldContain "about the caller"
    }

    // Issue #2083: these are judged on the form whoever looks, so a fact about the caller would never be there.
    "a rule judged on the form alone may not name a fact about the caller, the platform's or a label's" {
        /** What the reload of a client says, whose one workflow has a lock holding when [lockWhen] does, and what [rule] adds. */
        fun refused(id: String, lockWhen: String = "#always", rule: WfDefBuilder.() -> Unit = {}): String {
            write(cxt, id) {
                defineClient(clientDef(id))
                cfact("isAuditor", "People", "True when the caller holds the auditor label.", userLabel = "auditor", scope = CScope.caller)
                cfact("flagged", "Notes", "The form is flagged.", scope = CScope.form)
                trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The note.") }
                workflow("noting", WfEntry.normal) {
                    task("jot", "Jot it") {
                        trait("note")
                        save("save", "Save", WfSaveKind.edit)
                        saveWhen(CFACTS.loggedIn)
                    }
                    lock("note", writableVia = "jot", whenCfacts = lockWhen)
                    rule()
                }
            }
            return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty()
        }
        for ((i, fact) in listOf(CFACTS.loggedIn, "isAuditor").withIndex()) {
            val named = "names '$fact' (about the caller)"
            refused("labelfacts2083elig$i") { eligibility("mine", fact, "Not for this form.") } shouldContain
                "has an eligibility test 'mine' that $named"
            refused("labelfacts2083rule$i") { formFact("flagged", fact) } shouldContain "has a 'flagged' form-fact rule that $named"
            refused("labelfacts2083lock$i", lockWhen = fact) shouldContain "has a lock on trait 'note' that $named"
        }
    }

    // Issue #2082: what the Users editor says of a label that gives a fact.
    "a label's uses say what the rules testing its fact let a holder do" {
        fun usesOf(by: TestUser, label: String): List<UserLabelUse> =
            UserLabelDetail.listFrom(by.getData(UADEP.userLabelSuggestions)).single { it.label == label }.uses
        usesOf(admin, "auditor").map { it.sentence } shouldContainExactly listOf(
            "Sets a form's type to “Audit”", "Gives the fact “isAuditor”, which the client's rules can test",
        )
        val reviewing = usesOf(admin, "reviewer")
        reviewing.map { it.kind } shouldContainExactly
            listOf(UserLabelUseKind.overrides, UserLabelUseKind.saves, UserLabelUseKind.gives)
        reviewing.map { it.workflowId } shouldContainExactly listOf("review", "sign", null)
        reviewing[0].let {
            it.sentence shouldBe "Overrides the lock on “Ask” in “review”"
            it.withheld shouldBe "override the lock on “Ask” in “review”"
        }
        reviewing[1].let {
            it.sentence shouldBe "Saves “Sign off the ask” in “sign”"
            it.cfact shouldBe "isReviewer"
        }
    }

    "a rule is judged by what the fact does to it, not searched for its name" {
        val id = "labeluses2082"
        write(cxt, id) {
            defineClient(clientDef(id))
            cfact("isAuditor", "People", "True when the caller holds the auditor label.", userLabel = "auditor", scope = CScope.caller)
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            cfact("settled", "Notes", "The form is settled.", scope = CScope.form)
            trait("ScoreEntry", "score", setOf(GedraDataType.formDoc), "The score.", readWhen = "isReviewer|settled") {
                property("text", "The score.")
            }
            trait("MemoEntry", "memo", setOf(GedraDataType.formDoc), "A memo.", readWhen = "isReviewer") { property("text", "The memo.") }
            // Anyone but an auditor: the label keeps its holder out, so it lets them do nothing.
            ftype("ordinary", "Ordinary", setWhen = "~isAuditor") { trait("memo") }
            workflow("scoring", WfEntry.normal) {
                task("give", "Give a score") {
                    trait("score")
                    save("save", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer" })
                    // Both facts are the one label's, so there is no other way than it.
                    saveWhen("${WFC.reviewer}|isReviewer")
                }
                task("watch", "Watch it") {
                    trait("memo")
                    save("save", "Save", WfSaveKind.edit)
                    display {
                        whenCfacts("isAuditor") { text("Auditors only read this.") }
                        otherwise { defaultRendering() }
                    }
                }
                lock("score", writableVia = "give")
            }
            uiBlockOverlay(HMENU.block) {
                items(HFLD.menu) { menuItem(HMENU.workflows, "Scoring", cfactExpression = "isReviewer,${CFACTS.app}") }
            }
        }
        GedraConfigReload.reloadClient(cxt, id)
        val chief = TestUser.create(cxt, "chief@$id.test", level = ROLE.admin, userClient = id)
        val details = UserLabelDetail.listFrom(chief.getData(UADEP.userLabelSuggestions)).associateBy { it.label }
        details.getValue("auditor").uses.map { it.sentence } shouldContainExactly listOf(
            "Changes what “Watch it” in “scoring” shows", "Gives the fact “isAuditor”, which the client's rules can test",
        )
        val reviewing = details.getValue("reviewer").uses
        reviewing.map { it.sentence } shouldContainExactly listOf(
            "Saves “Give a score” in “scoring”", "Sees “Score” on a form", "Sees “Memo” on a form",
            "Is offered “Scoring” in the menu", "Gives the fact “isReviewer”, which the client's rules can test",
        )
        // A settled form shows the score to anyone, so only what needs the label is said to be missing without it.
        reviewing.mapNotNull { it.withheld } shouldContainExactly
            listOf("save “Give a score” in “scoring”", "see “Memo” on a form")
    }

    "a use says which other labels would do, and which rules a label keeps its holder from meeting" {
        val id = "labelalts2082"
        write(cxt, id) {
            val labels = listOf("auditor", "legal", "reviewer", "senior")
            defineClient(clientDef(id, labels))
            for (label in labels - "senior") {
                val fact = "is${label.replaceFirstChar { it.uppercase() }}"
                cfact(fact, "People", "True when the caller holds the $label label.", userLabel = label, scope = CScope.caller)
            }
            for (given in listOf("either", "same", "steps")) {
                cfact("${given}Decided", "Deciding", "The $given decision was made.", scope = CScope.engagement)
            }
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The note.") }
            workflow("deciding", WfEntry.normal) {
                task("write", "Write it") {
                    trait("note")
                    save("save", "Save", WfSaveKind.edit)
                    saveWhen("~isAuditor")
                }
                task("either", "Either decides") { approval("eitherDecided", "Decide.", "Decide", approveWhen = "isReviewer|isLegal") }
                // Two labels giving the one fact the default rule tests.
                task("same", "Same fact") {
                    approval("sameDecided", "Decide.", "Decide")
                    function(userHasLabel { label = "legal" })
                    function(userHasLabel { label = "senior" })
                }
                // Either gives the first step, and only a reviewer who is no auditor the second.
                task("steps", "In steps") {
                    approvalSteps(
                        "stepsDecided",
                        listOf(
                            WfApprovalStep("first", "First", "Look.", "Looked", "isLegal|isAuditor", null, null),
                            WfApprovalStep("second", "Second", "Sign.", "Sign", "isReviewer,~isAuditor", null, null),
                        ),
                    )
                }
                lock("note", writableVia = "write")
            }
        }
        GedraConfigReload.reloadClient(cxt, id)
        val chief = TestUser.create(cxt, "chief@$id.test", level = ROLE.admin, userClient = id)
        fun usesOf(label: String) = UserLabelDetail.listFrom(chief.getData(UADEP.userLabelSuggestions)).single { it.label == label }.uses
            .filter { it.kind != UserLabelUseKind.gives }.map { Triple(it.taskId, it.kind, it.otherLabels) }
        usesOf("reviewer") shouldContainExactly listOf(
            Triple("either", UserLabelUseKind.approves, listOf("legal")),
            Triple("steps", UserLabelUseKind.approves, emptyList()),
        )
        usesOf("legal") shouldContainExactly listOf(
            Triple("either", UserLabelUseKind.approves, listOf("reviewer")),
            Triple("same", UserLabelUseKind.approves, listOf("senior")),
            Triple("steps", UserLabelUseKind.approves, listOf("auditor")),
        )
        usesOf("senior") shouldContainExactly listOf(Triple("same", UserLabelUseKind.approves, listOf("legal")))
        // One step needs an auditor or a legal reviewer, and another holds against an auditor: both are said.
        usesOf("auditor") shouldContainExactly listOf(
            Triple("write", UserLabelUseKind.blocks, emptyList()),
            Triple("steps", UserLabelUseKind.approves, listOf("legal")),
            Triple("steps", UserLabelUseKind.blocks, emptyList()),
        )
    }

    "a label fact's declaration round-trips through its stored slot" {
        val entries = gedraConfigToEntries(gedraConfig(cxt, "x", clientNamespace(client), client) { audits() })[CCT.cfactDef].orEmpty()
        entries.first() shouldBe mapOf(
            CCT.name to "isAuditor", CCT.group to "People", CCT.description to "True when the caller holds the auditor label.",
            CCT.toFrontend to false, CCT.userLabel to "auditor",
            CCT.scope to "caller",
        )
        // A blank one, as an editor clearing the field sends it, is read back as none rather than failing the bundle.
        val blank = entries.first() + (CCT.userLabel to "")
        val back = reassembleGedraConfig(cxt, "x", clientNamespace(client), client, mapOf(CCT.cfactDef to listOf(blank)))
        back.cfacts.single().userLabel shouldBe null
    }
})
