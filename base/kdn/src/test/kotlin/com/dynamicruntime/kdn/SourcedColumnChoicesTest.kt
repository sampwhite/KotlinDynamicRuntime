package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CUS
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.ListingColumn
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.formDocsQueryDefName
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.report.RRUN
import com.dynamicruntime.common.gedra.report.ReportSource
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * A listing column over a field whose choices are drawn from a source (issue #1970) -- the form's type, whose choices are
 * the client's ftypes (`kdr:ftypes`) -- has them as a column over written choices does (issues #1500, #1508): the
 * summary carries them with their labels, a search matches a label, the column sorts in their order, the query type
 * names the source, and the column editor says the field offers choices. Asked when the listing is read, so a type
 * renamed or added shows after its client reloads. A report's column over it has them too (issue #1949), as its listing
 * and a run describe it. Over the shared instance, with a client of its own.
 */
class SourcedColumnChoicesTest : StringSpec({
    val cxt = TestInstances.default("sourcedColumns1970")
    val client = "sourced1970"

    fun config(types: GedraConfigBuilder.() -> Unit): GedraConfig =
        gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(GT.name),
                ),
            )
            types()
            traitUsage(GT.name, "Name", $$"${name}")
            traitUsage(GT.ftype, "Form type", $$"${ftype}", columnId = "ftype")
            report("byType", "By type") {
                column("type", "Type", "${ReportSource.form.name}.${GT.ftype}.${GT.ftypeField}")
                groupBy = listOf("type")
            }
        }

    fun write(config: GedraConfig) {
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("sourced", client).also { it.userId = 19700L }, config)
        GedraConfigReload.reloadClient(cxt, client)
    }
    write(
        config {
            ftype("lead", "Lead", mayLeave = true)
            ftype("video", "Video", mayLeave = true)
            ftype("memo", "Memo", mayLeave = true)
        },
    )
    val user = TestUser.create(cxt, "u@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)
    fun create(name: String, type: String) {
        val entries = listOf(
            mapOf(GE.traitId to GT.name, GE.data to mapOf(GT.nameField to name)),
            mapOf(GE.traitId to GT.ftype, GE.data to mapOf(GT.ftypeField to type)),
        )
        user.postItem(GEP.formDocCreate, mapOf(GDF.entries to entries))
    }
    create("A", "memo")
    create("B", "lead")
    create("C", "video")

    val formDocs = clientPath(GEP.formDocs, client)

    /** Each row's name, in the order the listing answered. */
    fun names(query: Map<String, Any?> = emptyMap()): List<String> = user.getItems(formDocs, query).map { row ->
        row[GDF.displayValues].toJsonListOfMaps().first { it[UF.columnId] == GT.name }[UF.value].toString()
    }

    fun choices(): List<Pair<String, String>> {
        val listing = user.client.sendJsonGetRequest(formDocs, emptyMap())
        return ListingColumn.listFrom(listing[EP.summary].toJsonMapOrEmpty()[GDF.columns]).first { it.columnId == "ftype" }
            .choices.map { it.value to it.label }
    }

    "a column over the form's type carries the client's types, by label" {
        choices() shouldBe listOf("lead" to "Lead", "video" to "Video", "memo" to "Memo")
        // The row's value stays the stored id; the table shows the label.
        user.getItems(formDocs).flatMap { row -> row[GDF.displayValues].toJsonListOfMaps() }
            .filter { it[UF.columnId] == "ftype" }.map { it[UF.value] }.toSet() shouldBe setOf("lead", "video", "memo")
    }

    "a search matches a type's label, and the column sorts in the types' order" {
        names(mapOf("ftype" to "Video")) shouldBe listOf("C")
        names(mapOf("ftype" to "memo")) shouldBe listOf("A")
        names(mapOf(GSORT.sort to "${GSORT.displayColumnPrefix}ftype", GSORT.sortDir to GSORT.asc)) shouldBe listOf("B", "C", "A")
    }

    "the query type names the source, and the column editor says the field offers choices" {
        val query = SchemaService.get(cxt).storeFor(client).types.getValue(formDocsQueryDefName()).properties
        query.getValue("ftype").valueType.let {
            it.optionsSource shouldBe FTYPE.optionsSource
            it.openOptions shouldBe true
        }
        val trait = admin.getItem(UADEP.clientUsages)[CUS.traits].toJsonListOfMaps().first { it[CCT.traitId] == GT.ftype }
        trait[CUS.fields].toJsonListOfMaps().single()[CUS.hasChoices] shouldBe true
    }

    "a report's column over the form's type names each type by its label, in its listing and its run" {
        fun typeChoices(columns: Any?) = columns.toJsonListOfMaps().single { it[RRUN.columnId] == "type" }[RRUN.choices]
            .toJsonListOfMaps().map { it[RRUN.value] to it[RRUN.label] }
        val types = listOf("lead" to "Lead", "video" to "Video", "memo" to "Memo")
        val listed = admin.getItems(UADEP.reports).single { it[RRUN.reportId] == "byType" }
        typeChoices(listed[RRUN.columns]) shouldBe types
        val run = admin.client.sendJsonGetRequest(UADEP.reportRun, mapOf(RRUN.reportId to "byType"))
        typeChoices(run[EP.summary].toJsonMapOrEmpty()[RRUN.columns]) shouldBe types
        // The rows keep the stored ids, as a downloaded file does; the page shows the labels.
        admin.getItems(UADEP.reportRun, mapOf(RRUN.reportId to "byType"))
            .map { it[RRUN.values].toJsonMapOrEmpty()["type"] }.toSet() shouldBe setOf("lead", "video", "memo")
    }

    "a type renamed or added shows in the column once its client reloads" {
        write(
            config {
                ftype("lead", "Prospect", mayLeave = true)
                ftype("video", "Video", mayLeave = true)
                ftype("memo", "Memo", mayLeave = true)
                ftype("note", "Note", mayLeave = true)
            },
        )
        choices() shouldBe listOf("lead" to "Prospect", "video" to "Video", "memo" to "Memo", "note" to "Note")
        names(mapOf("ftype" to "Prospect")) shouldBe listOf("B")
    }
})
