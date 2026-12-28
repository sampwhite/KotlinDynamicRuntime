package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.RCF
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SLM
import com.dynamicruntime.common.schema.computeValue
import com.dynamicruntime.common.schema.stampWhen
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * An edit save from a page that does not show every field of a trait (issue #2140): it sends each entry whole, as it
 * believes the entry will be, and names the fields it has controls for; the save writes those and leaves the rest as
 * stored. What such a page sends is `embed`'s `EmbedSendTest`, whose scenarios these are the other half of.
 */
class PageFieldsTest : StringSpec({
    val cxt = TestInstances.default("pageFields2140")
    val client = "pagefields2140"
    val dataType = "${clientNamespace(client)}.${traitDataTypeName("NotesEntry")}"

    val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev,
                audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("NotesEntry", "notes", setOf(GedraDataType.formDoc), "Notes on a form.") {
            property("note", "A note.")
            property("extra", "More.")
            property("urgent", "Whether it is urgent.") { type = SCT.boolean }
            property("kind", "What kind of note it is.", required = true) { default = "plain" }
            property("address", "Where.") {
                type = SCT.kObject
                property("city", "The city.")
                property("zip", "The postal code.")
                property("country", "The country.", required = true) { default = "no" }
            }
        }
        trait("YearlyEntry", "yearly", setOf(GedraDataType.formDoc), "One for each year.") {
            primaryKey("year")
            property("year", "The year.", required = true) { type = SCT.integer }
            property("goal", "The goal.")
            property("result", "The result.")
        }
        // `why` is given only when there is a problem, and `approver` only when the amount is over 100.
        trait("ProblemEntry", "problem", setOf(GedraDataType.formDoc), "Whether something went wrong.") {
            property("any", "Whether there is a problem.") { type = SCT.boolean }
            property("why", "What it is.")
            presentWhen("why", on = "any", value = true)
        }
        trait("SpendEntry", "spend", setOf(GedraDataType.formDoc), "A purchase.") {
            property("amount", "How much.") { type = SCT.integer }
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            property("approver", "Who approved it.")
            onWrite(computeValue("large", "amount > 100"))
            presentWhen("approver", on = "large", value = true)
        }
        // A purchase that is dated when it comes to have no approver.
        trait("OrderEntry", "order", setOf(GedraDataType.formDoc), "A purchase, dated when it has no approver.") {
            property("amount", "How much.") { type = SCT.integer }
            property("large", "Whether it is over 100.") { type = SCT.boolean; derived = true }
            property("approver", "Who approved it.")
            property("freeAt", "When it came to have no approver.") { dateTime(); derived = true }
            onWrite(computeValue("large", "amount > 100"), stampWhen("freeAt", "(approver ?: '') == ''"))
            presentWhen("approver", on = "large", value = true)
        }
        workflow("start", WfEntry.creation) {
            task("all", "All of it") {
                trait("problem", required = false)
                trait("spend", required = false)
                trait("order", required = false)
                trait("notes", required = false)
                trait("yearly", required = false)
                save("create", "Create")
            }
        }
        workflow("edit", WfEntry.coreDetails) {
            task("all", "All of it") {
                trait("problem", required = false)
                trait("spend", required = false)
                trait("order", required = false)
                trait("notes", required = false)
                trait("yearly", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        // Its form shows every field but `urgent`, whatever a page has.
        workflow("part", WfEntry.normal) {
            alterType(
                dataType,
                mapOf(
                    SCH.layout to mapOf(
                        SL.mode to SLM.authoritative,
                        SL.schemaFields to listOf("note", "extra", "kind", "address").map { mapOf(SL.field to it) },
                    ),
                ),
            )
            task("all", "Part of it") {
                trait("notes", required = false)
                save("save", "Save", WfSaveKind.edit)
            }
        }
        // While a form is engaged with it, nobody who owns the form may change its notes.
        workflow("held", WfEntry.normal) {
            task("review", "Review") {
                trait("notes")
                saveWhen("~${RCF.isOwner}")
                save("save", "Save", WfSaveKind.edit)
            }
            lock("notes", writableVia = "review")
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client), config)
    GedraConfigReload.reloadClient(cxt, client)

    val user = TestUser.create(cxt, "visitor@$client.test", userClient = client)
    val savePath = clientPath(GEP.workflowSave, client)

    fun entry(traitId: String, data: Map<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to data)
    fun newForm(vararg entries: Map<String, Any?>): String = user.postData(
        savePath,
        mapOf(WFD.workflowId to "start", GDF.taskId to "all", GDF.saveId to "create", GDF.entries to entries.toList()),
    )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
    fun edit(id: String, entries: List<Map<String, Any?>>, fields: Map<String, List<String>>?, workflow: String = "edit") = buildMap {
        put(WFD.workflowId, workflow)
        put(GDF.taskId, "all")
        put(GDF.saveId, "save")
        put(GDF.gedraId, id)
        put(GDF.entries, entries)
        fields?.let { put(GDF.pageFields, it) }
    }
    fun stored(id: String, traitId: String = "notes"): List<Map<String, Any?>> =
        user.getItem(clientPath(GEP.formDoc, client), mapOf(GDF.gedraId to id))[GDF.entries].toJsonListOfMaps()
            .filter { it[GE.traitId] == traitId }.map { it[GE.data].toJsonMapOrEmpty() }

    val full = mapOf(
        "note" to "old", "extra" to "kept?", "urgent" to true, "kind" to "special",
        "address" to mapOf("city" to "Oslo", "zip" to "0150", "country" to "se"),
    )

    // A website's page has boxes for two of an entry's fields, and says so in its save. While a visitor fills them in, somebody else
    // changes a third field. The page sends the whole entry as it read it, the old third value included. Only the two
    // fields the page has are written, so the other person's change survives.
    "the fields a page has are written, and the others stay as stored, whatever the page thinks they are" {
        val form = newForm(entry("notes", full))
        // The page read the form before somebody else changed `extra`; what it sends for that is not written.
        val sent = full + mapOf("note" to "new", "urgent" to false, "extra" to "stale")
        user.postData(savePath, edit(form, listOf(entry("notes", sent)), mapOf("notes" to listOf("note", "urgent"))))
        stored(form) shouldBe listOf(full + mapOf("note" to "new", "urgent" to false))
    }

    "a field the page has and its entry leaves out is cleared" {
        val form = newForm(entry("notes", full))
        user.postData(savePath, edit(form, listOf(entry("notes", full - "note")), mapOf("notes" to listOf("note", "urgent"))))
        stored(form) shouldBe listOf(full - "note")
        // A whole section emptied: what the page shows is cleared, and no more.
        val emptied = entry("notes", full - "note" - "urgent" - "extra")
        user.postData(savePath, edit(form, listOf(emptied), mapOf("notes" to listOf("note", "urgent", "extra"))))
        stored(form) shouldBe listOf(mapOf("kind" to "special", "address" to full["address"]))
    }

    // The stored note is of a `special` kind, and its address is in Sweden. Both fields must have an answer, with the defaults
    // `plain` and Norway. A page without boxes for them sends an entry without them. The stored answers stay: the page
    // did not say that they are gone, so there is nothing for a default to fill in.
    "a default is not stored over an answer the page does not show" {
        val form = newForm(entry("notes", full))
        // Sent without them, the required `kind` and `address.country` are given their defaults on the way in.
        val sent = mapOf("note" to "new", "address" to mapOf("city" to "Bergen"))
        user.postData(savePath, edit(form, listOf(entry("notes", sent)), mapOf("notes" to listOf("note", "address.city"))))
        val address = mapOf("city" to "Bergen", "zip" to "0150", "country" to "se")
        stored(form) shouldBe listOf(full + mapOf("note" to "new", "address" to address))
    }

    "a trait the form has none of is stored with what the page has, and its defaults" {
        val form = newForm(entry("yearly", mapOf("year" to 2024)))
        user.postData(savePath, edit(form, listOf(entry("notes", mapOf("note" to "new"))), mapOf("notes" to listOf("note", "urgent"))))
        stored(form) shouldBe listOf(mapOf("note" to "new", "kind" to "plain"))
    }

    "an entry of a keyed trait is the one its key names, though the page has no control for the key" {
        val form = newForm(entry("yearly", mapOf("year" to 2024, "goal" to "a")), entry("yearly", mapOf("year" to 2025, "goal" to "b")))
        val sent = entry("yearly", mapOf("year" to 2025, "goal" to "b", "result" to "met"))
        user.postData(savePath, edit(form, listOf(sent), mapOf("yearly" to listOf("result"))))
        stored(form, "yearly") shouldBe listOf(
            mapOf("year" to 2024L, "goal" to "a"),
            mapOf("year" to 2025L, "goal" to "b", "result" to "met"),
        )
    }

    "a workflow's own list of fields still applies, to what the page has" {
        val form = newForm(entry("notes", full))
        user.postData(clientPath(GEP.workflowEngage, client), mapOf(WFD.workflowId to "part", GDF.gedraId to form))
        // The page has two of the fields its form shows: the others stay, as does the one the form does not show.
        val sent = full + mapOf("note" to "new", "address" to mapOf("zip" to "0150", "country" to "se"))
        user.postData(savePath, edit(form, listOf(entry("notes", sent)), mapOf("notes" to listOf("note", "address.city")), "part"))
        stored(form) shouldBe listOf(full + mapOf("note" to "new", "address" to mapOf("zip" to "0150", "country" to "se")))
        // One the form does not show is refused when the page has an answer for it, as without a list of the page's.
        val withUrgent = edit(form, listOf(entry("notes", sent)), mapOf("notes" to listOf("note", "urgent")), "part")
        user.expectError(EXC.badInput, savePath, withUrgent).toString() shouldContain "does not show 'urgent'"
    }

    // A reviewer's workflow has locked a form's notes while its owner is on a page that shows both the notes and a yearly goal. The
    // owner changes the goal, and the page sends the notes back as they were. That is no change to the notes, so the lock has
    // nothing to refuse, and the goal is saved. Had the owner changed the note, the save would have been refused.
    "a locked trait the visitor did not change does not refuse the save" {
        val form = newForm(entry("notes", full), entry("yearly", mapOf("year" to 2024, "goal" to "a")))
        user.postData(clientPath(GEP.workflowEngage, client), mapOf(WFD.workflowId to "held", GDF.gedraId to form))
        val fields = mapOf("notes" to listOf("note", "address.city"), "yearly" to listOf("goal"))
        val yearly = entry("yearly", mapOf("year" to 2024, "goal" to "b"))
        // The page has only some of the fields, and sends those as they are.
        user.postData(savePath, edit(form, listOf(entry("notes", full), yearly), fields))
        stored(form) shouldBe listOf(full)
        stored(form, "yearly") shouldBe listOf(mapOf("year" to 2024L, "goal" to "b"))
        user.expectError(EXC.conflict, savePath, edit(form, listOf(entry("notes", full + ("note" to "new")), yearly), fields))
        stored(form) shouldBe listOf(full)
    }

    // A form says that there was a problem, and why. A page that asks only whether there was one saves "no". The explanation no
    // longer applies, and the visitor has no box to clear it in, so the save clears it. Refusing would leave them stuck.
    "an answer that rules out a field the page does not show clears it, where it would otherwise refuse the save" {
        val form = newForm(entry("problem", mapOf("any" to true, "why" to "Rain")))
        user.postData(savePath, edit(form, listOf(entry("problem", mapOf("any" to false))), mapOf("problem" to listOf("any"))))
        stored(form, "problem") shouldBe listOf(mapOf("any" to false))
    }

    // A purchase over 100 names who approved it, and whether it is over 100 is computed by the server. A page that has only the
    // amount lowers it to 50. The approver no longer applies, by a value the page cannot know, and is cleared in the same way.
    "a computed value that rules out a field the page does not show clears it too" {
        val form = newForm(entry("spend", mapOf("amount" to 500, "approver" to "Kim")))
        val spend = entry("spend", mapOf("amount" to 50, "approver" to "Kim"))
        user.postData(savePath, edit(form, listOf(spend), mapOf("spend" to listOf("amount"))))
        stored(form, "spend") shouldBe listOf(mapOf("amount" to 50L, "large" to false))
    }

    // The same again, for a purchase that is dated when it comes to have no approver. The save that clears the approver is the one
    // that dates it, though the approver was still there when the page sent it.
    "a field cleared by a computed value is gone for a time stamp that asks about it" {
        val form = newForm(entry("order", mapOf("amount" to 500, "approver" to "Kim")))
        stored(form, "order").single().containsKey("freeAt") shouldBe false
        user.postData(savePath, edit(form, listOf(entry("order", mapOf("amount" to 50))), mapOf("order" to listOf("amount"))))
        val now = stored(form, "order").single()
        (now - "freeAt") shouldBe mapOf("amount" to 50L, "large" to false)
        now.containsKey("freeAt") shouldBe true
    }

    // The same lowered amount, from a page that does show the approver, still filled in. The save is refused, naming the approver,
    // so the page can say so beside the box. An answer a person can see is theirs to take away.
    "a page that shows the field an answer rules out is refused instead" {
        val form = newForm(entry("spend", mapOf("amount" to 50)))
        val both = entry("spend", mapOf("amount" to 50, "approver" to "Kim"))
        user.expectError(EXC.badInput, savePath, edit(form, listOf(both), mapOf("spend" to listOf("amount", "approver"))))
    }

    "a field the trait does not have, and a part of a list's rows, are refused" {
        val form = newForm(entry("notes", full))
        for (path in listOf("adress.city", "address.town", "note.text")) {
            user.expectError(EXC.badInput, savePath, edit(form, listOf(entry("notes", full)), mapOf("notes" to listOf("note", path))))
                .toString() shouldContain "names '$path'"
        }
        stored(form) shouldBe listOf(full)
    }

    // A save of a workflow's whole form, which names no fields of a page, sends an entry holding only a note. It replaces what is
    // stored: the optional answers are gone, and the required `kind`, which was `special`, is its default again.
    "without the page's fields an entry is replaced" {
        val form = newForm(entry("notes", full))
        user.postData(savePath, edit(form, listOf(entry("notes", mapOf("note" to "only"))), null))
        stored(form) shouldBe listOf(mapOf("note" to "only", "kind" to "plain"))
    }

    "fields of a trait that is not sent are refused" {
        val form = newForm(entry("notes", full))
        val fields = mapOf("notes" to listOf("note"), "yearly" to listOf("goal"))
        user.expectError(EXC.badInput, savePath, edit(form, listOf(entry("notes", full)), fields))
            .toString() shouldContain "no entry of it is sent"
    }
})
