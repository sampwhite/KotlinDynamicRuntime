package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import io.kotest.matchers.collections.shouldNotContain
import com.dynamicruntime.common.gedra.ImpactKind
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.ConfigImpact
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEdit
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.GedraPatchTarget
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.stampWhen
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Instant

/**
 * `stampWhen` on a running node (issue #2032): a trait's `releasedAt`, stamped when `released` turns true, kept while it
 * stays true, and cleared when it turns false, through a workflow's creation save, a core details save, and direct
 * edits, whatever the caller sends for the stamp. One client on the shared instance.
 *
 * "Released" is this client's own yes-or-no question, which somebody answers on the form. The platform has no such state,
 * and no fact is worked out here. The stories below say "released" for a form whose answer is yes, and "withdrawn" for one whose
 * answer was changed back to no.
 */
class StampWhenFlowTest : StringSpec({
    val cxt = TestInstances.default("stampWhen2032")
    val client = "stamp2032"
    val trait = "release"

    GedraConfigService.get(cxt).writeConfig(
        cxt.mkSubContext("setup", client),
        gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("ReleaseEntry", trait, setOf(GedraDataType.formDoc), "Whether a thing is released, and since when.") {
                property("released", "Whether it is released.") { type = SCT.boolean }
                property("note", "A note.")
                property("releasedAt", "When it was last released; stamped, not supplied.") {
                    dateTime()
                    derived = true
                }
                onWrite(stampWhen("releasedAt", "released"))
            }
            workflow("make", WfEntry.creation) {
                task("start", "Start") {
                    trait(trait)
                    save("create", "Create")
                }
            }
            workflow("details", WfEntry.coreDetails) {
                task("edit", "Edit") {
                    trait(trait)
                    save("save", "Save", WfSaveKind.edit)
                }
            }
        },
    )
    GedraConfigReload.reloadClient(cxt, client)
    val user = TestUser.create(cxt, "u@$client.test", userClient = client)
    val savePath = clientPath(GEP.workflowSave, client)
    fun asUser(): KdrCxt = cxt.mkSubContext("stampEdit", client).also { it.userId = user.userId }

    fun service() = GedraDataService.get(cxt)
    fun stored(formId: String): Map<String, Any?> {
        val row = service().queryGedra(cxt.mkSubContext("read", client), formId, GedraDataType.formDoc, ReadScope.ofClient(client))!!
        return row.entries.first { it[GE.traitId].toOptStr() == trait }[GE.data].toJsonMapOrEmpty()
    }
    fun stamp(formId: String): Instant? = stored(formId)["releasedAt"].toOptStr()?.let { Instant.parse(it) }

    /** A workflow save of the trait's [data]: the creation's when [formId] is null, else the core details'. */
    fun save(data: Map<String, Any?>, formId: String? = null): String {
        val args = buildMap {
            put(GDF.workflowId, if (formId == null) "make" else "details")
            put(GDF.taskId, if (formId == null) "start" else "edit")
            put(GDF.saveId, if (formId == null) "create" else "save")
            formId?.let { put(GDF.gedraId, it) }
            put(GDF.entries, listOf(mapOf(GE.traitId to trait, GE.data to data)))
        }
        val res = user.postData(savePath, args)
        res["saved"] shouldBe true
        return formId ?: res.toJsonMapOrEmpty()["item"].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!
    }

    /** A direct edit of the trait, as its owner: a merge, or a replace of its whole data. */
    fun edit(formId: String, data: Map<String, Any?>, replace: Boolean = false) {
        val action = if (replace) GedraEditAction.addOrReplace else GedraEditAction.addOrMerge
        val target = GedraPatchTarget(GedraId.parse(formId), listOf(GedraEdit(action, trait, data = data)))
        service().patchGedras(asUser(), mapOf(GedraDataType.formDoc to listOf(target)), ReadScope.ofClient(client))
    }

    // Somebody creates a form with the answer "released: yes", and sends a release date from years ago. The server sets the date, and
    // it is now. A form created with the answer no has no date.
    "a creation save stamps the release, and a sent stamp is ignored" {
        val formId = save(mapOf("released" to true, "releasedAt" to "2020-01-01T00:00:00Z"))
        val at = stamp(formId).shouldNotBeNull()
        at shouldNotBe Instant.parse("2020-01-01T00:00:00Z")
        // Unreleased on its creation: no stamp.
        stamp(save(mapOf("released" to false))).shouldBeNull()
    }

    // A released form is edited three ways: a page saves it without the date, a program replaces it with a date of its own, and
    // another program changes only a note. Each time the first date stays, since it was released then and still is.
    "the stamp is kept through edits that leave it out or send another" {
        val formId = save(mapOf("released" to true))
        val at = stamp(formId).shouldNotBeNull()
        // A core details save sends the trait's data without the derived stamp.
        save(mapOf("released" to true, "note" to "edited"), formId)
        stamp(formId) shouldBe at
        // A replace of the whole entry, with another stamp.
        edit(formId, mapOf("released" to true, "releasedAt" to "2020-01-01T00:00:00Z"), replace = true)
        stamp(formId) shouldBe at
        // A merge of an unrelated field.
        edit(formId, mapOf("note" to "merged"))
        stamp(formId) shouldBe at
    }

    // The release is withdrawn, so there is no longer a date on which it was released, and the one it had is cleared.
    "the stamp is cleared on unrelease" {
        val formId = save(mapOf("released" to true))
        stamp(formId).shouldNotBeNull()
        save(mapOf("released" to false), formId)
        stamp(formId).shouldBeNull()
    }

    // Released an hour ago, withdrawn, and released again now. The date is the latest release's. The first is not kept anywhere.
    "released again later: the new time, not the first one" {
        // Created an hour back, by a context whose clock is behind, so the release now is measurably later.
        val earlier = asUser().also { it.nowTimeOffsetInSeconds = -3600 }
        val entry = mapOf(GE.traitId to trait, GE.data to mapOf("released" to true))
        val formId = service().createGedra(earlier, GedraDataType.formDoc, listOf(entry)).gedraId.fullId
        val first = stamp(formId).shouldNotBeNull()
        edit(formId, mapOf("released" to false))
        stamp(formId).shouldBeNull()
        edit(formId, mapOf("released" to true))
        val second = stamp(formId).shouldNotBeNull()
        (second.toEpochMilliseconds() - first.toEpochMilliseconds() >= 3_000_000) shouldBe true
    }

    // The nightly recompute works out every computed value again. A date on which something happened cannot be worked out from the
    // answers, so it is left as it is, and the form does not count as out of date.
    "a recompute keeps the stamp, and finds the form current" {
        val formId = save(mapOf("released" to true))
        val at = stamp(formId).shouldNotBeNull()
        val readCxt = cxt.mkSubContext("read", client)
        val row = service().queryGedra(readCxt, formId, GedraDataType.formDoc, ReadScope.ofClient(client))!!
        service().computedDataCurrent(cxt, row) shouldBe true
        service().recomputeDerivedState(cxt, row)
        stamp(formId) shouldBe at
    }

    /** Writes the client [other], whose releases are dated only once [stamped]. */
    fun writeOther(other: String, stamped: Boolean, description: String = "A release.") = GedraConfigService.get(cxt).writeConfig(
        cxt.mkSubContext("setup", other),
        gedraConfig(cxt, "main", clientNamespace(other), other) {
            defineClient(
                ClientDef(
                    clientId = other, name = other, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("ReleaseEntry", trait, setOf(GedraDataType.formDoc), description) {
                property("released", "Whether it is released.") { type = SCT.boolean }
                property("releasedAt", "When it was last released.") {
                    dateTime()
                    derived = true
                }
                if (stamped) onWrite(stampWhen("releasedAt", "released"))
            }
        },
    )

    // A form was released an hour ago, before its client kept the date of a release. The date is added to the configuration, and
    // the recompute finds a released form without one. Nobody recorded when it was released, so it is given the time of the
    // recompute, which is wrong and looks like any other. Nobody can correct it, since a stamp that is sent is ignored.
    "a recompute stamps what was true before the stamp existed with its own time" {
        val other = "stamp2141"
        writeOther(other, stamped = false)
        GedraConfigReload.reloadClient(cxt, other)
        val owner = cxt.mkSubContext("stampOwner", other).also { it.userId = 21411L; it.nowTimeOffsetInSeconds = -3600 }
        val entry = mapOf(GE.traitId to trait, GE.data to mapOf("released" to true))
        val made = service().createGedra(owner, GedraDataType.formDoc, listOf(entry))
        writeOther(other, stamped = true)
        GedraConfigReload.reloadClient(cxt, other)
        val before = cxt.instanceNow()
        service().recomputeDerivedState(cxt, made)
        val row = service().queryGedra(cxt, made.gedraId.fullId, GedraDataType.formDoc, ReadScope.unrestricted)!!
        val at = Instant.parse(row.entries.single()[GE.data].toJsonMapOrEmpty()["releasedAt"].toString())
        (at.toEpochMilliseconds() >= before.toEpochMilliseconds()) shouldBe true
    }

    "an unrelated change is not reported as recomputing a stamp that both configurations would make" {
        val other = "stamp2032b"
        // Released before the stamp existed, so stored without one.
        writeOther(other, stamped = false)
        GedraConfigReload.reloadClient(cxt, other)
        val owner = cxt.mkSubContext("stampOwner", other).also { it.userId = 20320L }
        val entry = mapOf(GE.traitId to trait, GE.data to mapOf("released" to true))
        service().createGedra(owner, GedraDataType.formDoc, listOf(entry))
        // The stamp arrives; the form keeps waiting for the recompute.
        writeOther(other, stamped = true)
        GedraConfigReload.reloadClient(cxt, other)
        // A change of wording only: under both, the form would be stamped alike, so nothing is reported for it. The two
        // runs of the report used to stamp separately, which differed only when they fell in different milliseconds, so
        // this guards the outcome but cannot reliably catch that race.
        writeOther(other, stamped = true, description = "A release, reworded.")
        val latest = GedraConfigService.get(cxt).readLatest(owner, GedraId.of(GedraConfigType.configDoc, other, "main"))!!
        ConfigImpact.reportFor(cxt, other, listOf(latest), anyTier = true).findings.map { it.kind } shouldNotContain
            ImpactKind.valuesRecomputed
    }
})
