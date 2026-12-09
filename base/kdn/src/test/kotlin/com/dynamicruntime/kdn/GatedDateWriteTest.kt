package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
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
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * A hidden day and moment (`g-visibleWhen`) sent back as stored by a caller the gate hides them from (issue #2060): a raw
 * editor's round trip, which keeps them, while a change to either is refused. The sample's `VisibleWhenWriteTest` covers
 * the gate on text; a date is its own case, since the patch coerces it before the gate compares it with the stored text.
 */
class GatedDateWriteTest : StringSpec({
    val cxt = TestInstances.default("gatedDate2060")
    val client = "gated2060"

    val config = gedraConfig(cxt, "${client}cfg", clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local),
            ),
        )
        trait("VisitEntry", "visit", setOf(GedraDataType.formDoc), "A visit.") {
            property("note", "What was seen.")
            property("due", "When the report is due.") { dayOnlyDate(); visibleWhen = CFACTS.hasAdminLevel }
            property("seen", "When it was looked at.") { dateTime(); visibleWhen = CFACTS.hasAdminLevel }
        }
    }
    GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 20601L }, config)
    GedraConfigReload.reloadClient(cxt, client)

    val owner = TestUser.create(cxt, "owner@$client.test", userClient = client)
    val admin = TestUser.create(cxt, "admin@$client.test", level = ROLE.admin, userClient = client)

    fun visit(gid: String): Map<String, Any?> = admin.getItem(GEP.formDoc, mapOf(GDF.gedraId to gid))[GDF.entries]
        .toJsonListOfMaps().single()[GE.data].toJsonMapOrEmpty()

    fun patch(gid: String, data: Map<String, Any?>): Map<String, Any?> {
        val edit = mapOf(GED.action to GedraEditAction.addOrReplace.name, GE.traitId to "visit", GE.data to data)
        val target = mapOf(GDF.gedraId to gid, GPF.edits to listOf(edit))
        return mapOf(GPF.targets to mapOf(GedraDataType.formDoc.name to listOf(target)))
    }

    // The client's own endpoint coerces a patch's data by the client's types, so a date reaches the gate as a day or a
    // moment; the shared one leaves it as the text sent. Both are compared with the stored text.
    for (path in listOf(GEP.patch, clientPath(GEP.patch, client))) {
        "a hidden day and moment sent back as stored are kept, and a change to either is refused: $path" {
            val entry = mapOf(GE.traitId to "visit", GE.data to mapOf("note" to "Roof."))
            val gid = owner.postItem(GEP.formDocCreate, mapOf(GDF.entries to listOf(entry)))[GDF.gedraId].toOptStr()!!
            admin.postItems(path, patch(gid, mapOf("note" to "Roof.", "due" to "2026-12-09", "seen" to "2026-12-09T18:30:00Z")))
            val stored = visit(gid)

            owner.postItems(path, patch(gid, stored + ("note" to "Roof and gutters.")))
            visit(gid) shouldBe stored + ("note" to "Roof and gutters.")

            owner.expectError(EXC.notAuthorized, path, patch(gid, stored + ("due" to "2026-12-10")))
            owner.expectError(EXC.notAuthorized, path, patch(gid, stored + ("seen" to "2026-12-09T18:31:00Z")))
            visit(gid) shouldBe stored + ("note" to "Roof and gutters.")
        }
    }
})
