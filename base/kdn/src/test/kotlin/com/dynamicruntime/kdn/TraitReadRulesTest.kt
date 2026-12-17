package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.filekind.FKIND
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.ctaFilterByUser
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.ADF
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldContain

/**
 * A trait's read rule (issue #2077): a reviewer's notes on a lead, which only a holder of the reviewer label (and the
 * client's administrators) is given, on the form's own reads, and which nobody else may write -- nor find in the forms
 * list, its suggestions, or a file the notes link (issue #2078). Over the shared instance, a client of its own.
 */
class TraitReadRulesTest : StringSpec({
    val cxt = TestInstances.default("readWhen2077")
    val client = "readwhen2077"

    fun clientDef(id: String) = ClientDef(
        clientId = id, name = id, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), userLabels = listOf("reviewer"),
    )

    /** A lead's ask, which its owner makes, and the reviewer's notes on it, read and written by reviewers alone. */
    fun GedraConfigBuilder.leads(id: String) {
        defineClient(clientDef(id))
        cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
        cfact("signed", "Review", "The review was signed off.", scope = CScope.engagement)
        trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
        trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "The reviewer's notes.", readWhen = "isReviewer") {
            property("text", "The notes.")
            property("photo", "A photograph of the site.") { dataFile(FKIND.png) }
        }
        // A column in the forms list from the notes, searched by a fragment (issue #2078).
        traitUsage("notes", "Notes", $$"${text}", substring = true, columnId = "notesText")
        // A reviewer making a lead may start the notes; nobody else is asked for them.
        workflow("make", WfEntry.creation) {
            task("start", "Start") {
                trait("ask", required = false)
                trait("notes")
                save("create", "Create", WfSaveKind.create)
            }
        }
        workflow("review", WfEntry.normal) {
            task("rev", "Review the ask") {
                trait("notes")
                save("save", "Save", WfSaveKind.edit)
                saveWhen("isReviewer")
            }
            // An approval showing what it signs off: the ask, and the notes to whoever may read them.
            task("sign", "Sign off the review") {
                approval("signed", "Read the review, then sign it off.", "Sign off", showTraits = listOf("ask", "notes"))
                function(userHasLabel { label = "reviewer" })
            }
            lock("notes", writableVia = "rev")
        }
    }

    fun write(on: KdrCxt, id: String, build: GedraConfigBuilder.() -> Unit) = GedraConfigService.get(on).writeConfig(
        on.mkSubContext("setup", id).also { it.userId = 20771L },
        gedraConfig(on, "${id}cfg", clientNamespace(id), id, build = build),
    )

    write(cxt, client) { leads(client) }
    GedraConfigReload.reloadClient(cxt, client)

    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    // An editor reads every form of the client, so only the label tells the two apart.
    val editor = TestUser.create(cxt, "editor@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    val reviewer = TestUser.create(cxt, "reviewer@$client.test", capabilities = listOf(ROLE.editor), userClient = client)
    admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))

    fun entry(traitId: String, text: String) = mapOf(GE.traitId to traitId, GE.data to mapOf("text" to text))

    /** A lead of [owner]'s, in review, with the reviewer's notes saved on it. */
    fun reviewedLead(): String {
        val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry("ask", "A demo?"))))[GDF.gedraId].toOptStr()!!
        owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "review"))
        reviewer.postData(
            GEP.workflowSave,
            mapOf(
                WFD.workflowId to "review", GDF.taskId to "rev", GDF.saveId to "save", GDF.gedraId to gid,
                GDF.entries to listOf(entry("notes", "Keen, but no budget yet.")),
            ),
        )
        return gid
    }

    /** A PNG's first bytes, then some more: enough for the upload to take it as one. */
    val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(100)

    fun TestUser.traitsOf(gid: String): List<String?> =
        getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries].toJsonListOfMaps().map { it[GE.traitId].toOptStr() }

    fun TestUser.review(gid: String): Map<String, Any?> = getData(GEP.workflowView, mapOf(GDF.gedraId to gid, WFD.workflowId to "review"))

    fun TestUser.reviewTask(gid: String, taskId: String = "rev"): Map<String, Any?> =
        review(gid)[WFD.tasks].toJsonListOfMaps().single { it[WFD.id] == taskId }

    fun TestUser.startTask(): Map<String, Any?> =
        getData(GEP.workflowView, mapOf(WFD.workflowId to "make"))[WFD.tasks].toJsonListOfMaps().single()

    /** The traits the sign-off's approval shows [this] caller, and those it gives entries for. */
    fun TestUser.signOffShows(gid: String): Pair<List<Any?>, List<Any?>> {
        val approval = reviewTask(gid, "sign")[WVF.approval].toJsonMapOrEmpty()
        return approval[WVF.shownTraits].toJsonListOfMaps().map { it[WFD.traitId] } to
            approval[WVF.entries].toJsonListOfMaps().map { it[GE.traitId] }
    }

    fun editNotes(gid: String, text: String, photo: String? = null) = mapOf(
        GPF.targets to mapOf(
            GedraDataType.formDoc.name to listOf(
                mapOf(
                    GDF.gedraId to gid,
                    GPF.edits to listOf(
                        mapOf(
                            GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "notes",
                            GE.data to listOfNotNull("text" to text, photo?.let { "photo" to it }).toMap(),
                        ),
                    ),
                ),
            ),
        ),
    )

    val formDocs = clientPath(GEP.formDocs, client)

    /** The forms list as [this] caller is given it, for [args]: each row's id, its traits, and its notes column. */
    fun TestUser.listed(args: Map<String, Any?> = emptyMap()): List<Triple<String?, List<String?>, Any?>> =
        getItems(formDocs, args).map { row ->
            val notes = row[GDF.displayValues].toJsonListOfMaps().firstOrNull { it[UF.columnId] == "notesText" }?.get(UF.value)
            Triple(row[GDF.gedraId].toOptStr(), row[GDF.entries].toJsonListOfMaps().map { it[GE.traitId].toOptStr() }, notes)
        }

    "a trait is given only to a caller its read rule lets in, and to the client's administrators" {
        val gid = reviewedLead()
        reviewer.traitsOf(gid) shouldContain "notes"
        admin.traitsOf(gid) shouldContain "notes"
        // The owner, and an editor who reads every form, are given the form without it.
        owner.traitsOf(gid) shouldNotContain "notes"
        editor.traitsOf(gid) shouldNotContain "notes"
        owner.traitsOf(gid) shouldContain "ask"
    }

    "the workflow view draws it for no caller it hides it from, and judges the task on the whole form" {
        val gid = reviewedLead()
        val theirs = reviewer.reviewTask(gid)
        theirs[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] } shouldContain "notes"
        theirs[WVF.entries].toJsonListOfMaps().map { it[GE.traitId] } shouldContain "notes"
        val owners = owner.reviewTask(gid)
        owners[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] } shouldNotContain "notes"
        owners[WVF.entries].toJsonListOfMaps().map { it[GE.traitId] } shouldNotContain "notes"
        // The notes are there, so the task is complete, for the owner as for the reviewer.
        owners[WVF.status].toJsonMapOrEmpty()[CDF.complete] shouldBe true
        // Nor does an approval show them.
        reviewer.signOffShows(gid) shouldBe (listOf("ask", "notes") to listOf("ask", "notes"))
        owner.signOffShows(gid) shouldBe (listOf("ask") to listOf("ask"))
        // Nor a lock: the owner is not told the review locks a trait they are not shown.
        fun TestUser.locked() = review(gid)[WVF.lockedTraits].toJsonListOfMaps().map { it[WFD.traitId] }
        admin.locked() shouldContain "notes"
        owner.locked() shouldNotContain "notes"
    }

    "a creation view asks its maker for no trait they may not read, and judges the task without it, as the save does" {
        val theirs = reviewer.startTask()
        theirs[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] } shouldContain "notes"
        theirs[WVF.status].toJsonMapOrEmpty()[CDF.complete] shouldBe false
        val owners = owner.startTask()
        owners[WFD.traits].toJsonListOfMaps().map { it[WFD.traitId] } shouldNotContain "notes"
        owners[WVF.status].toJsonMapOrEmpty()[CDF.complete] shouldBe true
        owner.postData(
            GEP.workflowSave,
            mapOf(
                WFD.workflowId to "make", GDF.taskId to "start", GDF.saveId to "create",
                GDF.entries to listOf(entry("ask", "A call?")),
            ),
        )
    }

    "a caller it hides a trait from may not write it, on an edit or a create" {
        val gid = reviewedLead()
        // An editor may edit the form, though not the trait the rule hides from them.
        editor.expectError(EXC.notAuthorized, GEP.patch, editNotes(gid, "Mine now."))[EP.errorMessage]
            .toString() shouldBe "You can't change Notes, since it isn't shown to you."
        reviewer.postData(GEP.patch, editNotes(gid, "Budget found."))
        val made = mapOf(GDF.entries to listOf(entry("ask", "A demo?"), entry("notes", "My own notes.")))
        owner.expectError(EXC.notAuthorized, GEP.formDocCreate, made)
        reviewer.postItem(GEP.formDocCreate, made)[GDF.entries].toJsonListOfMaps().map { it[GE.traitId] } shouldContain "notes"
        // An administrator passes, importing a form for the owner with the notes on it.
        val imported = admin.postData(
            GEP.formDocImport, mapOf(EI.user to owner.userId.toString(), GIF.data to mapOf(EP.items to listOf(made))),
        )[GIF.imported].toJsonListOfMaps()
        imported.size shouldBe 1
        // As does the server, writing for itself.
        val server = cxt.mkSubContext("server", client)
        GedraDataService.get(cxt).createGedra(server, GedraDataType.formDoc, made[GDF.entries].toJsonListOfMaps())
            .entries.map { it[GE.traitId] } shouldContain "notes"
    }

    "a refusal says nothing of what a hidden trait holds, nor whether the form has it" {
        val id = "readwhen2159"
        write(cxt, id) {
            defineClient(clientDef(id))
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
            trait("ScoreEntry", "score", setOf(GedraDataType.formDoc), "The reviewer's score.", readWhen = "isReviewer") {
                property("points", "From 1 to 5.") { type = SCT.integer }
                property("text", "Why.")
                property("code", "The review's code.") { unique = UNQ.owner }
            }
            trait("YearEntry", "year", setOf(GedraDataType.formDoc), "A year's score.", readWhen = "isReviewer") {
                primaryKey("year")
                property("year", "The year.", required = true)
                property("text", "How it went.")
            }
            workflow("edit", WfEntry.coreDetails) {
                task("all", "All of it") {
                    for (t in listOf("ask", "score", "year")) trait(t, required = false)
                    save("save", "Save", WfSaveKind.edit)
                }
            }
        }
        GedraConfigReload.reloadClient(cxt, id)
        val chief = TestUser.create(cxt, "admin@$id.test", level = ROLE.admin, userClient = id)
        val owner = TestUser.create(cxt, "owner@$id.test", userClient = id)
        fun data(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))
        val score = data("score", "points" to 4, "text" to "Strong", "code" to "R1")
        val year = data("year", "year" to "2025", "text" to "Good")
        fun made(vararg entries: Map<String, Any?>): Map<String, Any?> =
            chief.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList(), EI.user to owner.userId.toString()))
        val scored = made(data("ask", "text" to "A demo?"), score, year)
        val plain = made(data("ask", "text" to "A call?"))
        fun patch(form: Map<String, Any?>, edit: Map<String, Any?>, action: GedraEditAction, more: Map<String, Any?> = emptyMap()) = mapOf(
            GPF.targets to mapOf(
                GedraDataType.formDoc.name to listOf(
                    mapOf(GDF.gedraId to form[GDF.gedraId], GPF.edits to listOf(edit + more + (GED.action to action.name))),
                ),
            ),
        )
        fun told(path: String, body: Map<String, Any?>) = owner.expectError(EXC.notAuthorized, path, body)[EP.errorMessage]
        fun entryId(traitId: String) = scored[GDF.entries].toJsonListOfMaps().single { it[GE.traitId] == traitId }[GE.entryId]

        // On the shared endpoint and on the client's own.
        fun both(path: String) = listOf(path, clientPath(path, id))
        val (replace, merge, delete) = listOf(GedraEditAction.addOrReplace, GedraEditAction.addOrMerge, GedraEditAction.deleteOrNoOp)
        for (path in both(GEP.patch)) {
            val scores = listOf(
                patch(scored, score, replace), // what it holds
                patch(scored, data("score", "points" to 1), replace),
                patch(scored, data("score", "points" to 4), merge), // one field of it
                patch(scored, data("score", "points" to 5), merge),
                patch(scored, data("score"), delete),
                patch(scored, data("score", "points" to 4), merge, mapOf(GE.entryId to entryId("score"))),
                patch(scored, data("score", "points" to 4), merge, mapOf(GE.entryId to "another")),
                patch(plain, data("score"), delete), // a form without it
                patch(plain, score, replace),
                patch(plain, data("score", "points" to 4), merge, mapOf(GE.entryId to "another")),
            )
            scores.map { told(path, it) }.toSet() shouldBe setOf("You can't change Score, since it isn't shown to you.")
            val years = listOf(
                patch(scored, year, merge), patch(scored, data("year", "year" to "2025"), delete),
                patch(scored, data("year", "year" to "2024"), delete), patch(plain, data("year", "year" to "2025"), delete),
            )
            years.map { told(path, it) }.toSet() shouldBe setOf("You can't change Year, since it isn't shown to you.")
            // A patch is refused whole, whatever else it asks.
            val mixed = data("ask", "text" to "Both?") + (GED.action to merge.name)
            val asked = listOf(mixed, score + (GED.action to replace.name))
            told(
                path,
                mapOf(GPF.targets to mapOf("formDoc" to listOf(mapOf(GDF.gedraId to scored[GDF.gedraId], GPF.edits to asked)))),
            ) shouldBe scores.map { told(path, it) }.first()
        }
        // And by a workflow's save.
        fun save(form: Map<String, Any?>, entry: Map<String, Any?>) = mapOf(
            WFD.workflowId to "edit", GDF.taskId to "all", GDF.saveId to "save", GDF.gedraId to form[GDF.gedraId],
            GDF.entries to listOf(entry),
        )
        for (path in both(GEP.workflowSave)) {
            listOf(save(scored, score), save(scored, data("score", "points" to 1)), save(plain, score)).map { told(path, it) }.toSet()
                .size shouldBe 1
        }

        // Nor is it told whether another of their forms holds a unique value of it: asked outright, or as a form is imported.
        val ask = mapOf(UNQ.traitId to "score", UNQ.field to "code", UNQ.value to "R1")
        for (more in listOf(emptyMap(), mapOf(GDF.gedraId to plain[GDF.gedraId]))) {
            owner.getData(GEP.uniqueCheck, ask + more)[UNQ.taken] shouldBe false
            chief.getData(GEP.uniqueCheck, ask + more + (EI.user to owner.userId.toString()))[UNQ.taken] shouldBe true
        }
        for (forgive in listOf(false, true)) {
            listOf("R1", "R2").map { code ->
                val doc = mapOf(GDF.entries to listOf(data("ask", "text" to "Copied"), data("score", "code" to code)))
                told(GEP.formDocImport, mapOf(GIF.data to doc, GIF.forgiveInvalidEntries to forgive))
            }.toSet().size shouldBe 1
        }
        // Which names every hidden trait a document has, one with an invalid entry among them.
        val invalid = mapOf(GDF.entries to listOf(data("score", "points" to "many"), year))
        told(GEP.formDocImport, mapOf(GIF.data to invalid, GIF.forgiveInvalidEntries to true)) shouldBe
            "You can't change Score and Year, since they aren't shown to you."

        // Whoever it is shown to is answered as before, and nothing above changed the form.
        fun TestUser.applied(body: Map<String, Any?>) =
            postItems(GEP.patch, body).single()[GPF.outcomes].toJsonListOfMaps().single()[GPF.applied]
        chief.applied(patch(scored, score, replace)) shouldBe false
        chief.applied(patch(plain, data("score"), delete)) shouldBe false
        chief.expectError(EXC.badInput, GEP.patch, patch(scored, data("score", "points" to 4), merge, mapOf(GE.entryId to "another")))
        chief.applied(patch(scored, data("score", "points" to 5), merge)) shouldBe true
        owner.applied(patch(scored, data("ask", "text" to "A demo?"), replace)) shouldBe false
    }

    "a value another form holds is taken, but not said by which form when the trait is hidden on that one" {
        val id = "readheld2159"
        write(cxt, id) {
            defineClient(clientDef(id))
            cfact("signed", "Review", "The review was signed off.", scope = CScope.engagement)
            trait("AskEntry", "ask", setOf(GedraDataType.formDoc), "What they ask.") { property("text", "The ask.") }
            trait("GradeEntry", "grade", setOf(GedraDataType.formDoc), "The grade, shown once signed off.", readWhen = "signed") {
                property("code", "Its code.") { unique = UNQ.owner }
            }
            workflow("review", WfEntry.normal) {
                task("sign", "Sign it off") {
                    approval("signed", "Read it, then sign it off.", "Sign off", showTraits = listOf("ask"))
                    function(userHasLabel { label = "reviewer" })
                }
            }
        }
        GedraConfigReload.reloadClient(cxt, id)
        val chief = TestUser.create(cxt, "admin@$id.test", level = ROLE.admin, userClient = id)
        val owner = TestUser.create(cxt, "owner@$id.test", userClient = id)
        chief.postData(UADEP.userSetLabels, mapOf(ADF.userId to chief.userId, ADF.labels to listOf("reviewer")))
        fun grade(code: String) = mapOf(GE.traitId to "grade", GE.data to mapOf("code" to code))
        fun made(vararg entries: Map<String, Any?>): String = chief.postItem(
            GEP.formDocCreate, mapOf(GDF.entries to entries.toList(), EI.user to owner.userId.toString()),
        )[GDF.gedraId].toOptStr()!!
        fun sign(gid: String) {
            owner.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "review"))
            chief.postData(GEP.workflowApprove, mapOf(GDF.gedraId to gid, GDF.workflowId to "review", GDF.taskId to "sign"))
        }
        val signed = made(entry("ask", "A demo?")).also { sign(it) }
        val unsigned = made(entry("ask", "A call?"), grade("A-One"))

        fun TestUser.asked() = getData(
            GEP.uniqueCheck, mapOf(UNQ.traitId to "grade", UNQ.field to "code", UNQ.value to "a one", GDF.gedraId to signed),
        )
        fun TestUser.refused(): Map<String, Any?> {
            val edit = grade("a one") + (GED.action to GedraEditAction.addOrReplace.name)
            return expectError(
                EXC.badInput, GEP.patch,
                mapOf(GPF.targets to mapOf("formDoc" to listOf(mapOf(GDF.gedraId to signed, GPF.edits to listOf(edit))))),
            )
        }
        fun TestUser.isTold(by: String?, heldAs: String?) {
            val told = "Value 'a one' is already used by another of ${if (this === owner) "your" else "their"} forms" +
                heldAs?.let { ", as '$it'" }.orEmpty() + ". Choose a different one."
            val answer = asked()
            answer[UNQ.taken] shouldBe true
            answer[UNQ.message] shouldBe told
            answer[UNQ.heldAs] shouldBe heldAs
            answer[GDF.gedraId] shouldBe by
            val refusal = refused()
            refusal[EP.errorMessage].toString() shouldContain told
            refusal[EP.extraData].toJsonMapOrEmpty()[GDF.gedraId] shouldBe by
        }
        owner.isTold(by = null, heldAs = null)
        chief.isTold(by = unsigned, heldAs = "A-One")
        // Signed off, the other form shows its grade, and may be named.
        sign(unsigned)
        owner.isTold(by = unsigned, heldAs = "A-One")
    }

    "the forms list shows no caller a trait it hides from them, nor finds or orders their forms by its value" {
        val gid = reviewedLead()
        val theirs = reviewer.listed().single { it.first == gid }
        theirs.second shouldContain "notes"
        theirs.third shouldBe "Keen, but no budget yet."
        // The owner's row has no notes and an empty column; so has an editor's, who lists every form.
        for (caller in listOf(owner, editor)) {
            val row = caller.listed().single { it.first == gid }
            row.second shouldNotContain "notes"
            row.third shouldBe ""
        }
        // A search by the notes' value, by its column or the free-text term, finds the form for the reviewer alone.
        for (search in listOf(mapOf("notesTextContains" to "no budget"), mapOf(EI.q to "no budget"))) {
            reviewer.listed(search).map { it.first } shouldContain gid
            owner.listed(search) shouldBe emptyList()
            editor.listed(search) shouldBe emptyList()
        }
        // Nor does a sort by it order the forms: for the owner every value is blank, so both directions agree.
        reviewedLead()
        fun TestUser.sorted(dir: String) =
            listed(mapOf(GSORT.sort to "${GSORT.displayColumnPrefix}notesText", GSORT.sortDir to dir)).map { it.first }
        owner.sorted(GSORT.asc) shouldBe owner.sorted(GSORT.desc)
        reviewer.postData(GEP.patch, editNotes(gid, "A first note, sorted first."))
        reviewer.sorted(GSORT.asc).first() shouldBe gid
        reviewer.sorted(GSORT.desc).first() shouldNotBe gid
    }

    "field-value suggestions offer no value of a trait the caller may not read" {
        reviewedLead()
        fun TestUser.suggested() =
            getItems(clientPath(GEP.formDocValues, client), mapOf(UF.columnId to "notesText", EI.q to "keen")).map { it[UF.value] }
        reviewer.suggested() shouldContain "Keen, but no budget yet."
        editor.suggested() shouldBe emptyList()
        owner.suggested() shouldBe emptyList()
    }

    "a file linked only by a trait hidden from a caller is not read through the form by them" {
        val gid = reviewedLead()
        val sent = reviewer.client.sendRawBodyRequest(DFILE.uploadPath, mapOf(DFILE.name to "site.png", DFILE.mimeType to "image/png"), png)
        val photo = sent.rptResponseData?.jsonMap()?.get(EP.results).toJsonMapOrEmpty()[DFILE.fileId].toOptStr().shouldNotBeNull()
        reviewer.postData(GEP.patch, editNotes(gid, "With a photograph.", photo))
        fun TestUser.info(): Map<String, Any?> =
            this.client.sendGetRequest(DFILE.infoPath, mapOf(DFILE.fileId to photo)).rptResponseData?.jsonMap().orEmpty()
        // The owner reads the form, but not the notes, so not the file they link either.
        owner.info()[EP.status] shouldBe EXC.notFound.toLong()
        // Nor does an editor, whose scope is every file of the client, read one only a hidden trait links, or list it.
        editor.info()[EP.status] shouldBe EXC.notFound.toLong()
        fun TestUser.files() = getItems(DFILE.listPath).map { it[DFILE.fileId] }
        editor.files() shouldNotContain photo
        reviewer.files() shouldContain photo
        admin.files() shouldContain photo
        // Its uploader reads it still, without the label, but is told of no use of it in a trait hidden from them.
        admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to emptyList<String>()))
        try {
            reviewer.info()[EP.item].toJsonMapOrEmpty()[DFILE.name] shouldBe "site.png"
            val used = reviewer.getItem(DFILE.usedByPath, mapOf(DFILE.fileId to photo))
            used[DFILE.usedBy].toJsonListOfMaps() shouldBe emptyList()
            used[DFILE.hiddenForms] shouldBe 1L
        } finally {
            admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to reviewer.userId, ADF.labels to listOf("reviewer")))
        }
        // Given the reviewer label, the owner reads the file through the form, and is told where it is used.
        admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to owner.userId, ADF.labels to listOf("reviewer")))
        try {
            owner.info()[EP.item].toJsonMapOrEmpty()[DFILE.name] shouldBe "site.png"
            owner.getItem(DFILE.usedByPath, mapOf(DFILE.fileId to photo))[DFILE.usedBy].toJsonListOfMaps()
                .map { it[DFILE.traitId] } shouldBe listOf("notes")
        } finally {
            admin.postData(UADEP.userSetLabels, mapOf(ADF.userId to owner.userId, ADF.labels to emptyList<String>()))
        }
    }

    "a step assigned from a trait hidden from the caller names nobody to them in the forms list" {
        val id = "readwhen2078a"
        write(cxt, id) {
            defineClient(clientDef(id))
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            cfact("isHandler", "People", "The viewer handles claims.", scope = CScope.task)
            cfact("isAssignedHandler", "People", "The viewer is the claim's assigned handler.", scope = CScope.task)
            trait("ClaimEntry", "claim", setOf(GedraDataType.formDoc), "A claim.", readWhen = "isReviewer") {
                property("text", "What happened.")
                property("handler", "Who handles it.") { user("reviewer") }
            }
            trait("OutcomeEntry", "outcome", setOf(GedraDataType.formDoc), "How the claim was settled.") {
                property("text", "The settlement.")
            }
            workflow("handle", WfEntry.normal) {
                task("handle", "Handle the claim") {
                    trait("outcome")
                    save("save", "Save", WfSaveKind.edit)
                    function(userHasLabel { label = "reviewer"; cfact = "isHandler" })
                    function(
                        ctaFilterByUser {
                            trait = "claim"
                            valuePath = "handler"
                            fact = "isAssignedHandler"
                            filter = "isAssignedHandler|${CFACTS.hasAdminLevel}"
                            label = "Waiting on the assigned handler"
                            otherwise("isHandler|${CFACTS.hasAdminLevel}", "Waiting on a handler")
                        },
                    )
                }
            }
        }
        GedraConfigReload.reloadClient(cxt, id)
        val chief = TestUser.create(cxt, "admin@$id.test", level = ROLE.admin, userClient = id)
        fun editor(name: String, labels: List<String>) =
            TestUser.create(cxt, "$name@$id.test", capabilities = listOf(ROLE.editor), userClient = id, name = name).also {
                chief.postData(UADEP.userSetLabels, mapOf(ADF.userId to it.userId, ADF.labels to labels))
            }
        val handler = editor("Hal", listOf("reviewer"))
        val peer = editor("Pia", listOf("reviewer"))
        val outsider = editor("Oz", emptyList())
        val claim = mapOf(GE.traitId to "claim", GE.data to mapOf("text" to "A dent.", "handler" to handler.userId.toString()))
        val gid = chief.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(claim)))[GDF.gedraId].toOptStr()!!
        chief.postData(GEP.workflowEngage, mapOf(GDF.gedraId to gid, WFD.workflowId to "handle"))
        fun TestUser.row() = getItems(clientPath(GEP.formDocs, id), mapOf(GDF.withStates to true)).single { it[GDF.gedraId] == gid }
        fun Map<String, Any?>.assignee() = this[GDF.waitingReasons].toJsonListOfMaps().single()[WFS.ctaAssignee]
        fun Map<String, Any?>.stored() = this[GDF.states].toJsonListOfMaps().single { it[GE.traitId] == WFS.workflowState }
            .get(GE.data).toJsonMapOrEmpty()[WFS.ctaAssignee]
        // Another reviewer reads the claim, so is told whom the step waits on, and their name.
        val theirs = peer.row()
        theirs.assignee() shouldBe handler.userId.toString()
        theirs[GDF.users].toJsonMapOrEmpty().keys shouldContain handler.userId.toString()
        // One the claim is hidden from is told it waits on the assigned handler, but not who that is.
        val outsiders = outsider.row()
        outsiders[GDF.waitingReasons].toJsonListOfMaps().single()[WFS.ctaFilterLabel] shouldBe "Waiting on the assigned handler"
        outsiders.assignee() shouldBe null
        outsiders.stored() shouldBe null
        outsiders[GDF.users].toJsonMapOrEmpty().keys shouldNotContain handler.userId.toString()
    }

    "a rule that cannot be judged, and one creation cannot meet for the form's owner, are refused" {
        fun refused(id: String, build: GedraConfigBuilder.() -> Unit): String {
            write(cxt, id, build)
            return shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, id) }.message.orEmpty()
        }
        // A task's fact is no read's: the cscope check says so (issue #2088), and only it.
        refused("readwhen2077b") {
            defineClient(clientDef("readwhen2077b"))
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = WFC.isCta) { property("text", "The note.") }
        }.let {
            it shouldContain "has a readWhen that names '${WFC.isCta}' (about a task"
            it shouldContain "which a trait's readWhen never sees"
            Regex("names '${WFC.isCta}'").findAll(it).count() shouldBe 1
        }
        // A new form has no facts, so a trait shown only once it is decided is hidden from its owner as they make it.
        refused("readwhen2077c") {
            defineClient(clientDef("readwhen2077c"))
            cfact("decided", "Form", "True once the form is decided.", scope = CScope.engagement)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = "decided") { property("text", "The note.") }
            workflow("make", WfEntry.creation) {
                task("start", "Start") {
                    trait("note")
                    save("create", "Create", WfSaveKind.create)
                }
            }
        } shouldContain "hides it from the owner of a new form"
        // Nor may core details require one hidden from the owner until a later workflow's approval gives the form a fact.
        refused("readwhen2077d") {
            defineClient(clientDef("readwhen2077d"))
            cfact("decided", "Form", "True once the form is decided.", scope = CScope.engagement)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = "decided") { property("text", "The note.") }
            workflow("core", WfEntry.coreDetails) {
                task("details", "Details") {
                    trait("note")
                    save("save", "Save", WfSaveKind.edit)
                }
            }
            workflow("decide", WfEntry.normal) {
                task("approve", "Decide") {
                    approval("decided", "Decide the form.", "Decide")
                    function(userHasLabel { label = "reviewer" })
                }
            }
        } shouldContain "hides it from some of the forms' owners"
        // Nor one hidden from an owner without a label: core details are judged on the whole form, so they would never be
        // complete for that owner.
        refused("readwhen2077e") {
            defineClient(clientDef("readwhen2077e"))
            cfact("isReviewer", "People", "True when the caller holds the reviewer label.", userLabel = "reviewer", scope = CScope.caller)
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.", readWhen = "isReviewer") {
                property("text", "The note.")
            }
            workflow("core", WfEntry.coreDetails) {
                task("details", "Details") {
                    trait("note")
                    save("save", "Save", WfSaveKind.edit)
                }
            }
        } shouldContain "hides it from some of the forms' owners"
    }
})
