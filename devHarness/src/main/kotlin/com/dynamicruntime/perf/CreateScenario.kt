package com.dynamicruntime.perf

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.TestUser

/**
 * Which of the two costs a create is measured with (issue #1990): a name unique among its owner's forms, and a number a
 * counter fills as the form is saved. With neither, the caller sends the number, so every variant stores the same data.
 */
@Suppress("EnumEntryName")
enum class CreateVariant(val uniqueName: Boolean, val counted: Boolean) {
    plain(false, false),
    unique(true, false),
    counter(false, true),
    both(true, true),
}

/** How a form is created: through its creation workflow's save, the path a person's page takes, or the plain create. */
@Suppress("EnumEntryName")
enum class CreatePath(val endpoint: String) {
    workflow(GEP.workflowSave),
    direct(GEP.formDocCreate),
}

/** The names the scenario's client is configured with. Each name matches its value. */
@Suppress("ConstPropertyName")
object PERF {
    const val workflowId = "newRecord"
    const val taskId = "enter"
    const val saveId = "create"
    const val counterId = "recordNumber"

    const val nameTrait = "recordName"
    const val name = "name"
    const val numberTrait = "recordNumber"
    const val number = "number"
    const val detailsTrait = "recordDetails"
    const val category = "category"
    const val amount = "amount"
    const val contactTrait = "recordContact"
    const val email = "email"
    const val phone = "phone"
    const val notesTrait = "recordNotes"
    const val note = "note"
    const val dueOn = "dueOn"
}

/**
 * A client whose forms the performance harness creates (issue #1990): five simple traits -- a name, a number, details,
 * a contact, and notes, nine fields in all -- collected by one creation workflow, with the name unique for its owner and
 * the number from a counter as [variant] says. Defined, made live, and given its first user when constructed.
 */
class CreateScenario(val cxt: KdrCxt, val client: String, val variant: CreateVariant) {
    init {
        val setup = cxt.mkSubContext("perfSetup", client).also { it.userId = 19900L }
        GedraConfigService.get(cxt).writeConfig(setup, config())
        GedraConfigReload.reloadClient(cxt, client)
    }

    private fun config() = gedraConfig(cxt, "main", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
            ),
        )
        val forms = setOf(GedraDataType.formDoc)
        trait("RecordNameEntry", PERF.nameTrait, forms, "What the record is called.") {
            property(PERF.name, "The record's name.", required = true) {
                if (variant.uniqueName) unique = UNQ.owner
            }
        }
        trait("RecordNumberEntry", PERF.numberTrait, forms, "The record's number.") {
            property(PERF.number, "The record's number.", required = true) {
                if (variant.counted) counter = PERF.counterId
            }
        }
        trait("RecordDetailsEntry", PERF.detailsTrait, forms, "What kind of record, and its amount.") {
            property(PERF.category, "Its kind.", required = true) {
                option("supplies", "Supplies")
                option("travel", "Travel")
                option("services", "Services")
            }
            property(PERF.amount, "How much.") { type = SCT.number }
        }
        trait("RecordContactEntry", PERF.contactTrait, forms, "Whom to ask about it.") {
            property(PERF.email, "Their email.")
            property(PERF.phone, "Their phone.")
        }
        trait("RecordNotesEntry", PERF.notesTrait, forms, "Anything else.") {
            property(PERF.note, "A note.")
            property(PERF.dueOn, "When it is due.") { dayOnlyDate() }
        }
        if (variant.counted) {
            counter(PERF.counterId, "R-", digits = 6, description = "Numbers the records.", issue = CTR.issueOnSave)
        }
        workflow(PERF.workflowId, WfEntry.creation) {
            label = "New record"
            task(PERF.taskId, "Enter the record") {
                trait(PERF.nameTrait)
                // Filled by the counter when there is one, so a caller need not send it.
                trait(PERF.numberTrait, required = !variant.counted)
                trait(PERF.detailsTrait)
                trait(PERF.contactTrait)
                trait(PERF.notesTrait)
                save(PERF.saveId, "Create", WfSaveKind.create)
            }
        }
    }

    /** A user of the client, whose forms these are, calling in-process with its requests timed and its log lines not kept. */
    fun owner(email: String): TestUser = TestUser.create(cxt, email, userClient = client).also {
        it.client.captureLogs = false
        it.client.timing = true
    }

    /** The five entries of form [i]: its name is unique to it, and its number is left empty for the counter when there is one. */
    fun entries(i: Int): List<Map<String, Any?>> = buildList {
        add(entry(PERF.nameTrait, PERF.name to "Record $i"))
        // Present but empty when counted: the server fills a counter's field only in an entry that is sent.
        add(if (variant.counted) entry(PERF.numberTrait) else entry(PERF.numberTrait, PERF.number to "N-$i"))
        add(entry(PERF.detailsTrait, PERF.category to "travel", PERF.amount to 125.5 + i))
        add(entry(PERF.contactTrait, PERF.email to "pat$i@example.com", PERF.phone to "555-0100"))
        add(entry(PERF.notesTrait, PERF.note to "Booked for the spring meeting.", PERF.dueOn to "2026-12-15"))
    }

    private fun entry(traitId: String, vararg data: Pair<String, Any?>) = mapOf(GE.traitId to traitId, GE.data to mapOf(*data))

    /** Creates form [i] as [user] by [path], returning the request's handler: its status, and its [RequestHandler.timer]. */
    fun create(user: TestUser, i: Int, path: CreatePath): RequestHandler {
        val body = when (path) {
            CreatePath.workflow -> mapOf(
                WFD.workflowId to PERF.workflowId, GDF.taskId to PERF.taskId, GDF.saveId to PERF.saveId, GDF.entries to entries(i),
            )
            CreatePath.direct -> mapOf(GDF.entries to entries(i))
        }
        val handler = user.client.sendEditRequest(path.endpoint, null, body, HttpMethod.POST)
        if (handler.rptStatusCode != 200) {
            throw KdrException("Creating record $i by ${path.name} answered ${handler.rptStatusCode}: ${handler.rptResponseData}")
        }
        return handler
    }
}
