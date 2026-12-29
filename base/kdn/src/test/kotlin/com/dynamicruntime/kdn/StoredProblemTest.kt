package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraRecompute
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.FSV
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * A save answers for the problems it causes (issue #2139). Forms are stored under loose rules, which are then tightened, so
 * each holds a problem no save of its own made: an edit elsewhere is taken, and one that makes a problem, or that changes
 * the old value to another the rule refuses, is not. Nor does an entry stored before its trait was given a key hold up the
 * rest of its form (issue #2164). The rule itself is `causedBy`'s, in the kernel's tests.
 */
class StoredProblemTest : StringSpec({
    val cxt = TestInstances.default("storedProblem2139")
    val long = "far too long a note"

    /** Writes [client]'s rules, the notes' text and the purchases' amount bounded once [tight]. */
    fun write(client: String, tight: Boolean) {
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            trait("TitleEntry", "title", setOf(GedraDataType.formDoc), "What the form is called.") {
                property("text", "The title.")
                property("owner", "Whose it is.", required = tight)
            }
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") {
                property("text", "The note.") { if (tight) maxLength = 10 }
                property("by", "Who wrote it.")
                property("lines", "More of it.") { type = SCT.array; items { type = SCT.string; if (tight) maxLength = 5 } }
                property("rows", "What it lists.") {
                    type = SCT.array
                    items {
                        type = SCT.kObject
                        property("item", "What it is.")
                        property("count", "How many.") { type = SCT.integer }
                        property("owner", "Whose it is.", required = tight)
                    }
                }
            }
            // Only a large purchase is given a reason.
            trait("SpendEntry", "spend", setOf(GedraDataType.formDoc), "A purchase.") {
                property("large", "Whether it is large.") { type = SCT.boolean }
                property("reason", "Why it is large.")
                presentWhen("reason", on = "large", value = true)
            }
            trait("SecretEntry", "secret", setOf(GedraDataType.formDoc), "Not its owner's to read.", readWhen = "isReviewer") {
                property("text", "The secret.") { if (tight) maxLength = 10 }
            }
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            workflow("start", WfEntry.creation) {
                task("all", "All of it") {
                    for (t in listOf("title", "note", "spend")) trait(t, required = false)
                    save("create", "Create")
                }
            }
            workflow("edit", WfEntry.coreDetails) {
                task("titles", "Title") { trait("title", required = false); save("save", "Save", WfSaveKind.edit) }
                task("notes", "Notes") { trait("note", required = false); save("save", "Save", WfSaveKind.edit) }
                task("spending", "Spending") { trait("spend", required = false); save("save", "Save", WfSaveKind.edit) }
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
        GedraConfigReload.reloadClient(cxt, client)
    }

    fun entry(traitId: String, data: Map<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to data)
    fun patchBody(gid: String, traitId: String, data: Map<String, Any?>, action: GedraEditAction = GedraEditAction.addOrMerge) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(GDF.gedraId to gid, GPF.edits to listOf(entry(traitId, data) + (GED.action to action.name))),
            ),
        ),
    )
    fun saveBody(gid: String, task: String, traitId: String, data: Map<String, Any?>) = mapOf(
        WFD.workflowId to "edit", GDF.taskId to task, GDF.saveId to "save", GDF.gedraId to gid, GDF.entries to listOf(entry(traitId, data)),
    )

    /** A client whose rules were tightened over one form of [user]'s, [form]. */
    class Tightened(val client: String, val user: TestUser, val form: String) {
        fun stored(traitId: String): Map<String, Any?>? = user.getItem(GEP.formDoc, mapOf(GDF.gedraId to form))[GDF.entries]
            .toJsonListOfMaps().singleOrNull { it[GE.traitId] == traitId }?.get(GE.data)?.toJsonMapOrEmpty()

        /** The shared endpoint at [path], which takes a client's trait as it comes, and the client's own, which checks it. */
        fun both(path: String) = listOf(path, clientPath(path, client))
    }
    fun tightened(client: String, vararg entries: Map<String, Any?>): Tightened {
        write(client, tight = false)
        val user = TestUser.create(cxt, "pat@$client.test", userClient = client)
        val gid = user.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList()))[GDF.gedraId].toString()
        write(client, tight = true)
        return Tightened(client, user, gid)
    }
    fun refusal(user: TestUser, path: String, body: Map<String, Any?>): String =
        user.expectError(EXC.badInput, path, body)[EP.errorMessage].toString()

    val title = entry("title", mapOf("text" to "Trip", "owner" to "Pat"))
    val note = entry("note", mapOf("text" to long, "by" to "Pat"))

    // A form's note was fine when it was written, and is too long under a rule made since. Somebody changes the title. The note is not
    // their doing, so the title is saved. The form's state, worked out after the save, now says that the note's task is not
    // right, and the list finds the form among the invalid ones. Until that save, the list had it as it was before the rule.
    "an edit of one trait is saved while another holds an old problem, and the form then reads as invalid" {
        val t = tightened("stored2139a", title, note)
        fun listed(status: String) = t.user.getItems(GEP.formDocs, mapOf(GDF.formStatus to status)).map { it[GDF.gedraId] }
        listed(FSV.invalid) shouldNotContain t.form // as recorded before the rule
        for (path in t.both(GEP.patch)) t.user.postItems(path, patchBody(t.form, "title", mapOf("text" to "By patch $path")))
        for (path in t.both(GEP.workflowSave)) {
            val data = mapOf("text" to "By save $path", "owner" to "Pat")
            t.user.postData(path, saveBody(t.form, "titles", "title", data))[WSF.saved] shouldBe true
            t.stored("title") shouldBe data
        }
        t.stored("note") shouldBe mapOf("text" to long, "by" to "Pat")

        listed(FSV.invalid) shouldContain t.form
        listed(FSV.valid) shouldNotContain t.form
        val tasks = t.user.getData(clientPath(GEP.workflowView, t.client), mapOf(GDF.gedraId to t.form))[WFD.tasks].toJsonListOfMaps()
        tasks.associate { it[WFD.id] to it[WVF.status].toJsonMapOrEmpty()[CDF.valid] }
            .shouldContainExactly(mapOf("titles" to true, "notes" to false, "spending" to true))
    }

    "within one trait, an old problem is no matter left out of the edit or sent back unchanged" {
        val t = tightened("stored2139b", note)
        for ((i, path) in t.both(GEP.patch).withIndex()) {
            t.user.postItems(path, patchBody(t.form, "note", mapOf("by" to "Left out $i")))
            t.stored("note") shouldBe mapOf("text" to long, "by" to "Left out $i")
            t.user.postItems(path, patchBody(t.form, "note", mapOf("text" to long, "by" to "Sent $i"), GedraEditAction.addOrReplace))
            t.stored("note") shouldBe mapOf("text" to long, "by" to "Sent $i")
        }
        for ((i, path) in t.both(GEP.workflowSave).withIndex()) {
            t.user.postData(path, saveBody(t.form, "notes", "note", mapOf("text" to long, "by" to "Saved $i")))[WSF.saved] shouldBe true
            t.stored("note") shouldBe mapOf("text" to long, "by" to "Saved $i")
        }
        // And put right, it is put right.
        t.user.postItems(GEP.patch, patchBody(t.form, "note", mapOf("text" to "short")))
        for (path in t.both(GEP.patch)) refusal(t.user, path, patchBody(t.form, "note", mapOf("text" to long)))
    }

    // The same form, and this time somebody shortens the note, but not to within the limit. Whoever changes a value answers for it, so
    // the save is refused, although the note was worse before.
    "the old value changed to another the rule refuses is refused, however much nearer" {
        val t = tightened("stored2139c", note)
        for (path in t.both(GEP.patch)) refusal(t.user, path, patchBody(t.form, "note", mapOf("text" to "still longer")))
        for (path in t.both(GEP.workflowSave)) refusal(t.user, path, saveBody(t.form, "notes", "note", mapOf("text" to "still longer")))
        t.stored("note") shouldBe mapOf("text" to long, "by" to "Pat")
    }

    // A large purchase says why. Somebody sends only the answer that it is not large, as a merge. The reason is still stored, and a
    // small purchase may not have one, so the save is refused: the form was sound, and this edit would have made it wrong. The
    // refusal names the reason, and says nothing of the form's other, older problem.
    "an edit that contradicts a stored value is refused, naming it and not the form's old problem" {
        val t = tightened("stored2139d", note, entry("spend", mapOf("large" to true, "reason" to "A roof")))
        for (path in t.both(GEP.patch)) {
            refusal(t.user, path, patchBody(t.form, "spend", mapOf("large" to false))).let {
                it shouldContain "data.reason"
                it shouldNotContain "data.text"
            }
        }
        t.stored("spend") shouldBe mapOf("large" to true, "reason" to "A roof")
    }

    "a field required since may stay missing, and the trait reads as invalid until it is given" {
        val t = tightened("stored2139e", entry("title", mapOf("text" to "Trip")), entry("note", mapOf("text" to "ok")))
        fun titles() = t.user.getData(clientPath(GEP.workflowView, t.client), mapOf(GDF.gedraId to t.form))[WFD.tasks].toJsonListOfMaps()
            .single { it[WFD.id] == "titles" }[WVF.status].toJsonMapOrEmpty()[CDF.valid]
        for (path in t.both(GEP.patch)) t.user.postItems(path, patchBody(t.form, "note", mapOf("by" to path)))
        for (path in t.both(GEP.workflowSave)) t.user.postData(path, saveBody(t.form, "titles", "title", mapOf("text" to path)))
        t.stored("title") shouldBe mapOf("text" to clientPath(GEP.workflowSave, t.client))
        titles() shouldBe false
        t.user.postData(GEP.workflowSave, saveBody(t.form, "titles", "title", mapOf("text" to "Trip", "owner" to "Pat")))
        titles() shouldBe true
        // Taken away again, it is this save's doing.
        for (path in t.both(GEP.workflowSave)) refusal(t.user, path, saveBody(t.form, "titles", "title", mapOf("text" to "Trip")))
    }

    "an item of a list is matched by its place, so a row put above an old problem refuses the save" {
        val t = tightened("stored2139f", entry("note", mapOf("lines" to listOf("ok", "too long"))))
        for (path in t.both(GEP.patch)) {
            t.user.postItems(path, patchBody(t.form, "note", mapOf("lines" to listOf("ok", "too long", "end"))))
            t.user.postItems(path, patchBody(t.form, "note", mapOf("lines" to listOf("fine", "too long"))))
            refusal(t.user, path, patchBody(t.form, "note", mapOf("lines" to listOf("new", "ok", "too long")))) shouldContain "lines[2]"
        }
    }

    "a row put in the place of one missing a field has to have it, and the old row may still be edited" {
        val t = tightened("stored2139i", entry("note", mapOf("rows" to listOf(mapOf("item" to "desk", "count" to 1)))))
        fun rows(vararg rows: Map<String, Any?>) = patchBody(t.form, "note", mapOf("rows" to rows.toList()))
        for ((i, path) in t.both(GEP.patch).withIndex()) {
            t.user.postItems(path, rows(mapOf("item" to "desk", "count" to i + 2)))
            refusal(t.user, path, rows(mapOf("item" to "lamp", "count" to 9))) shouldContain "rows[0].owner"
            t.stored("note") shouldBe mapOf("rows" to listOf(mapOf("item" to "desk", "count" to i + 2)))
        }
    }

    "a new form, an import, and a trait the form did not have are held to the rule" {
        val t = tightened("stored2139g", title)
        for (path in t.both(GEP.formDocCreate)) refusal(t.user, path, mapOf(GDF.entries to listOf(note)))
        refusal(t.user, GEP.formDocImport, mapOf(GIF.data to mapOf(GDF.entries to listOf(note))))
        for (path in t.both(GEP.patch)) refusal(t.user, path, patchBody(t.form, "note", mapOf("text" to long)))
        val create = mapOf(WFD.workflowId to "start", GDF.taskId to "all", GDF.saveId to "create", GDF.entries to listOf(note))
        for (path in t.both(GEP.workflowSave)) refusal(t.user, path, create)
    }

    "the check of what is sent does not tell what a trait hidden from the caller holds" {
        val t = tightened("stored2139h", title)
        write(t.client, tight = false)
        val admin = TestUser.create(cxt, "admin@${t.client}.test", level = ROLE.admin, userClient = t.client)
        admin.postItems(GEP.patch, patchBody(t.form, "secret", mapOf("text" to long)))
        write(t.client, tight = true)
        t.stored("secret") shouldBe null
        // On the client's own endpoint, which checks what is sent before the form is read.
        val path = clientPath(GEP.patch, t.client)
        fun told(guess: String) = refusal(t.user, path, patchBody(t.form, "secret", mapOf("text" to guess)))
        told(long) shouldBe told(long.reversed())
        // Its old problem holds nobody else up.
        t.user.postItems(path, patchBody(t.form, "title", mapOf("text" to "Mine")))
        admin.postItems(path, patchBody(t.form, "secret", mapOf("text" to long)))
    }

    /** Writes [client]'s scores, and a reviewer's secret scores, with a rank worked out by [script]; one for each year once [keyed]. */
    fun writeScores(client: String, keyed: Boolean, script: String = "points * 2") {
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
                ),
            )
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
            fun score(typeName: String, traitId: String, readWhen: String?) =
                trait(typeName, traitId, setOf(GedraDataType.formDoc), "A score.", readWhen = readWhen) {
                    if (keyed) primaryKey("year")
                    property("year", "The year it is for.", required = keyed)
                    property("points", "From 1 to 5.") { type = SCT.integer }
                    property("rank", "Worked out from the points.") { type = SCT.integer; derived = true }
                    onWrite(computeValue("rank", script))
                }
            score("ScoreEntry", "score", null)
            score("SecretEntry", "secret", "isReviewer")
            workflow("edit", WfEntry.coreDetails) {
                task("asks", "Ask") { trait("ask", required = false); save("save", "Save", WfSaveKind.edit) }
                task("scores", "Score") { trait("score", required = false); save("save", "Save", WfSaveKind.edit) }
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
        GedraConfigReload.reloadClient(cxt, client)
    }

    /** An administrator, and an owner's form holding [entries], in a client whose scores are given a key after it is stored. */
    fun keyedSince(client: String, vararg entries: Map<String, Any?>): Pair<TestUser, Tightened> {
        writeScores(client, keyed = false)
        val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
        val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
        val made = admin.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList(), EI.user to owner.userId.toString()))
        writeScores(client, keyed = true)
        return admin to Tightened(client, owner, made[GDF.gedraId].toString())
    }
    fun entriesOf(user: TestUser, form: String, traitId: String) = user.getItem(GEP.formDoc, mapOf(GDF.gedraId to form))[GDF.entries]
        .toJsonListOfMaps().filter { it[GE.traitId] == traitId }

    // A reviewer scored somebody's form, and the scores have since been made one for each year. The score already stored has no year, so
    // nothing can address it. The form's owner may not see scores of this kind. Editing their own answer is no business of the
    // score's: it is saved, and nothing in the answer says that there is a score.
    "an entry stored before its trait was keyed stays as it is, and an edit of another trait is told nothing of it" {
        val (admin, t) = keyedSince("stored2164a", entry("ask", mapOf("text" to "A demo?")), entry("secret", mapOf("points" to 4)))
        val before = entriesOf(admin, t.form, "secret")
        for (path in t.both(GEP.patch)) t.user.postItems(path, patchBody(t.form, "ask", mapOf("text" to "By $path")))
        for (path in t.both(GEP.workflowSave)) {
            t.user.postData(path, saveBody(t.form, "asks", "ask", mapOf("text" to "By $path")))[WSF.saved] shouldBe true
        }
        t.stored("ask") shouldBe mapOf("text" to "By ${clientPath(GEP.workflowSave, t.client)}")
        t.stored("secret") shouldBe null
        entriesOf(admin, t.form, "secret") shouldBe before

        // Naming the trait, the owner is told what they are told of any form, with a score or without.
        val year = mapOf("year" to "2026", "points" to 1)
        val plain = t.user.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("ask", emptyMap()))))[GDF.gedraId].toString()
        for (path in t.both(GEP.patch)) {
            listOf(t.form, plain).map { t.user.expectError(EXC.notAuthorized, path, patchBody(it, "secret", year))[EP.errorMessage] }
                .toSet().size shouldBe 1
        }
    }

    // The same, with a score its owner may see. Giving the score its year in an edit would store it a second time beside the old one, so
    // the edit is refused, and says what is wrong.
    "an edit of the trait itself is refused, and says what is wrong with the entry" {
        val (admin, t) = keyedSince(
            "stored2164b", entry("ask", emptyMap()), entry("score", mapOf("points" to 3)), entry("secret", mapOf("points" to 4)),
        )
        val year = mapOf("year" to "2026", "points" to 3)
        val told = "holds a 'score' entry stored before the trait was keyed on 'year'"
        for (path in t.both(GEP.patch)) {
            for (action in GedraEditAction.entries) {
                refusal(t.user, path, patchBody(t.form, "score", year, action)) shouldContain told
            }
            refusal(admin, path, patchBody(t.form, "secret", year)) shouldContain "holds a 'secret' entry"
        }
        for (path in t.both(GEP.workflowSave)) refusal(t.user, path, saveBody(t.form, "scores", "score", year)) shouldContain told
        t.stored("score") shouldBe mapOf("points" to 3, "rank" to 6)
        // A trait the form does not hold yet is written with its key, and a new entry still has to have one.
        val plain = admin.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("ask", emptyMap()))))[GDF.gedraId].toString()
        admin.postItems(GEP.patch, patchBody(plain, "score", year))
        refusal(admin, GEP.patch, patchBody(plain, "score", mapOf("points" to 3))) shouldContain "supplies no value for it"
        refusal(admin, GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("score", mapOf("points" to 3)))))
    }

    // Budgets were one for each year, and are now one for each quarter. Two of those stored are for the same quarter, and nothing can
    // tell them apart any more. Saving another trait has to leave both of them, and the one with no quarter, where they are.
    "entries that share a key since it changed are all kept, and only an edit of their trait is refused" {
        val client = "stored2164d"
        fun writeBudgets(key: String?) {
            val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
                defineClient(
                    ClientDef(
                        clientId = client, name = client, usageType = ClientUsageType.dev,
                        audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    ),
                )
                trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
                trait("BudgetEntry", "budget", setOf(GedraDataType.formDoc), "A budget.") {
                    if (key != null) primaryKey(key)
                    property("year", "The year it is for.", required = key == "year")
                    property("quarter", "The quarter it is for.", required = key == "quarter")
                }
            }
            GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
            GedraConfigReload.reloadClient(cxt, client)
        }
        writeBudgets("year")
        val user = TestUser.create(cxt, "pat@$client.test", userClient = client)
        fun made(vararg budgets: Map<String, Any?>): String =
            user.postItem(GEP.formDocCreate, mapOf(GDF.entries to budgets.map { entry("budget", it) }))[GDF.gedraId].toString()
        val alike = listOf(mapOf("year" to "2024", "quarter" to "Q1"), mapOf("year" to "2025", "quarter" to "Q1"))
        val two = made(*alike.toTypedArray())
        val three = made(*alike.toTypedArray(), mapOf("year" to "2026"))
        // Keyed by the quarter, and then with no key, when a form may hold only one.
        for (key in listOf("quarter", null)) {
            writeBudgets(key)
            for (form in listOf(two, three)) {
                val before = entriesOf(user, form, "budget")
                before.size shouldBe if (form == two) 2 else 3
                for (path in listOf(GEP.patch, clientPath(GEP.patch, client))) {
                    user.postItems(path, patchBody(form, "ask", mapOf("text" to "By $path, $key")))
                    val more = refusal(user, path, patchBody(form, "budget", mapOf("year" to "2027", "quarter" to "Q1")))
                    more shouldContain "more than one 'budget' entry" + if (key == null) "," else " with the same 'quarter'"
                }
                entriesOf(user, form, "budget") shouldBe before
            }
        }
    }

    "a recompute reaches a form holding such an entry, and the entry itself" {
        val (admin, t) = keyedSince("stored2164c", entry("score", mapOf("points" to 3)), entry("secret", mapOf("points" to 4)))
        writeScores(t.client, keyed = true, script = "points * 10")
        val service = GedraDataService.get(cxt)
        val inClient = cxt.mkSubContext("recompute", t.client)
        fun row() = service.queryGedra(inClient, t.form, GedraDataType.formDoc, ReadScope.ofClient(t.client))!!
        GedraRecompute.computedDataCurrent(cxt, row()) shouldBe false
        GedraRecompute.recomputeDerivedState(cxt, row())
        GedraRecompute.computedDataCurrent(cxt, row()) shouldBe true
        entriesOf(admin, t.form, "score").single()[GE.data] shouldBe mapOf("points" to 3, "rank" to 30)
        entriesOf(admin, t.form, "secret").single()[GE.data] shouldBe mapOf("points" to 4, "rank" to 40)
    }
})
