package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.KdrCxt
import io.kotest.matchers.ints.shouldBeGreaterThan
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.commentRefusedMessage
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

/**
 * The config edit endpoints (issue #627), driven over the in-process HTTP client so the `clientAdmin` section
 * gate -- which lives in the dispatcher, not the handlers -- is exercised for real. The bundle round trip, the
 * version/publish transition through the endpoints, the trait-level accounting view, the reserved-namespace
 * refusal, and the section gate.
 *
 * Its own client, so nothing here depends on which configs `public` happens to hold.
 */
class GedraConfigEndpointTest : StringSpec({
    // Its own instance (issue #1075): it travels the instance clock (a case freezes and advances it), which is
    // instance-wide.
    val cxt: KdrCxt = Startup.mkTestBootCxt("gedraCfgEp", "gedraCfgEpTest")

    // A client-scoped administrator (ROLE.admin, no allClients): the config surface's intended caller. No
    // explicit client -- an unregistered client id fails authentication -- so the user takes the default and
    // the config is written under whatever client that is.
    fun admin(): TestUser = TestUser.create(cxt, "cfgadmin@example.com", level = ROLE.admin)

    // That client's own namespace (issue #949), which is where a client's configuration declares its types.
    val namespace: String by lazy { clientNamespace(admin().selfClient()!!) }

    // The cfact config [name] declares. Named for the config because every bundle here goes to the one client, and
    // the write judges it together with the client's others (issue #843): two declaring one cfact would conflict.
    fun ready(name: String): String = "${name}Ready"

    // A bundle's slots: its own cfact ([ready]), and a directly-declared shared type (so the namespace is
    // recoverable from a stored qualified type name).
    fun slots(name: String, readyDesc: String): Map<String, Any?> = mapOf(
        CCT.cfactDef to listOf(
            mapOf(CCT.name to ready(name), CCT.group to "grp", CCT.description to readyDesc, CCT.toFrontend to false, CCT.scope to "form"),
        ),
        CCT.schemaDef to listOf(
            mapOf(CCT.typeName to "$namespace.Shared", CCT.schema to mapOf(SCH.type to SCT.kObject)),
        ),
    )

    fun writeBundle(u: TestUser, name: String, readyDesc: String, impliedDelete: Boolean? = null): Map<String, Any?> =
        u.postData(
            CFEP.bundleWrite,
            buildMap {
                put(CFEP.name, name)
                put(CFEP.namespaceField, namespace)
                put(CFEP.slots, slots(name, readyDesc))
                if (impliedDelete != null) put(CFEP.impliedDelete, impliedDelete)
            },
        )

    "a bundle round-trips, versions and publishes through the endpoints" {
        val u = admin()
        val name = "roundtrip"
        val client = u.selfClient()

        // Write -> version 1, unpublished.
        val v1 = writeBundle(u, name, "Ready v1")
        v1[CFEP.version] shouldBe 1
        v1[CFEP.published] shouldBe false
        v1[CFEP.client] shouldBe client

        // Read the bundle back: identity, recovered namespace, and the slot contents.
        val bundle = u.getItem(CFEP.bundle, mapOf(CFEP.name to name))
        bundle[CFEP.name] shouldBe name
        bundle[CFEP.namespaceField] shouldBe namespace
        val bundleSlots = bundle[CFEP.slots].toJsonMapOrEmpty()
        bundleSlots.keys shouldContainExactlyInAnyOrder listOf(CCT.cfactDef, CCT.schemaDef)
        bundleSlots[CCT.cfactDef].toJsonListOfMaps().single()[CCT.description] shouldBe "Ready v1"

        // It appears in the listing.
        u.getItems(CFEP.bundles).map { it[CFEP.name].toOptStr() } shouldContain name

        // The entry-level view exposes each entry's accounting, its slot named as a patch names it (issue #1352).
        val entries = u.getItems(CFEP.slotEntries, mapOf(CFEP.name to name))
        entries.map { it[CFEP.slot].toOptStr() } shouldContainExactlyInAnyOrder listOf(CCT.cfactDef, CCT.schemaDef)
        entries.none { it.containsKey(GE.traitId) } shouldBe true
        val cfactEntry = entries.single { it[CFEP.slot].toOptStr() == CCT.cfactDef }
        cfactEntry[GE.entryId].toOptStr() shouldNotBe null
        cfactEntry[GE.createdAt].toOptStr() shouldNotBe null

        // Publish -> the latest revision is now published.
        val published = onlyConfig(u.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf(name))))
        published[CFEP.published] shouldBe true
        published[CFEP.publishedAt].toOptStr() shouldNotBe null

        // The next write starts revision 2.
        val v2 = writeBundle(u, name, "Ready v2")
        v2[CFEP.version] shouldBe 2
        v2[CFEP.published] shouldBe false
        u.getItem(CFEP.bundle, mapOf(CFEP.name to name))[CFEP.slots].toJsonMapOrEmpty()[CCT.cfactDef]
            .toJsonListOfMaps().single()[CCT.description] shouldBe "Ready v2"
    }

    // Issue #1136: the documentation dumps a bundle's `slots` as its definition, so they must carry nothing a write
    // stamps -- no entry ids, revisions or times. Those ride beside the slots (version, createdAt, ...), never in them,
    // so the same definition written again reads back identical.
    "a bundle's slots are the definition alone, unchanged by writing it again" {
        val u = admin()
        val name = "stable"
        writeBundle(u, name, "Ready")
        val first = u.getItem(CFEP.bundle, mapOf(CFEP.name to name))
        writeBundle(u, name, "Ready")
        val second = u.getItem(CFEP.bundle, mapOf(CFEP.name to name))
        second[CFEP.slots] shouldBe first[CFEP.slots]
        second[CFEP.slots] shouldBe slots(name, "Ready")
    }

    // Issue #1156: a write that asks for a reload is live at once; one that does not waits for a reload asked for, as a
    // production change should. That the reload is announced to the other nodes is GedraConfigSyncTest's.
    "a write asking for a reload is live at once; without it, it waits" {
        val u = admin()
        val client = u.selfClient()!!
        val name = "reloaded"
        fun live() = ready(name) in SchemaService.get(cxt).cfactsFor(client).names

        val quiet = writeBundle(u, name, "Ready")
        quiet.containsKey(CFEP.reloadField) shouldBe false
        live() shouldBe false

        val loud = u.postData(
            CFEP.bundleWrite,
            mapOf(CFEP.name to name, CFEP.namespaceField to namespace, CFEP.slots to slots(name, "Ready"), CFEP.reloadField to true),
        )
        val reload = loud[CFEP.reloadField].toJsonMapOrEmpty()
        reload[CFEP.client] shouldBe client
        (reload[CFEP.loaded] as Number).toInt() shouldBeGreaterThan 0
        live() shouldBe true
    }

    "a patch and a publish can ask for a reload too" {
        val u = admin()
        val name = "reloadedtoo"
        writeBundle(u, name, "Ready")
        // The reload is the answer's, once for every configuration changed (issue #1352), not each configuration's.
        val patched = u.postData(
            CFEP.bundlePatch,
            mapOf(CFEP.reloadField to true, CFEP.configs to listOf(mapOf(CFEP.name to name, CFEP.edits to listOf(
                    mapOf(
                        CFEP.slot to CCT.cfactDef, GED.action to GedraEditAction.addOrMerge.name,
                        GE.data to mapOf(CCT.name to ready(name), CCT.description to "Ready, patched"),
                    ),
                )))),
        )
        patched[CFEP.reloadField].toJsonMapOrEmpty()[CFEP.client] shouldBe u.selfClient()
        val published = u.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf(name), CFEP.reloadField to true))
        onlyConfig(published)[CFEP.published] shouldBe true
        published[CFEP.reloadField].toJsonMapOrEmpty()[CFEP.client] shouldBe u.selfClient()
        // Not asked, the answer carries no reload.
        u.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf(name))).containsKey(CFEP.reloadField) shouldBe false
    }

    "a patch edits one slot entry and leaves the rest (issue #732)" {
        val u = admin()
        val name = "patchtarget"
        writeBundle(u, name, "Ready v1") // its cfactDef (desc "Ready v1", group "grp") + schemaDef namespace.Shared

        // Merge a new description into the 'ready' cfact; touch nothing else.
        val patched = onlyConfig(u.postData(
            CFEP.bundlePatch,
            mapOf(CFEP.configs to listOf(mapOf(CFEP.name to name, CFEP.edits to listOf(
                    mapOf(
                        CFEP.slot to CCT.cfactDef, GED.action to GedraEditAction.addOrMerge.name,
                        GE.data to mapOf(CCT.name to ready(name), CCT.description to "Ready patched"),
                    ),
                )))),
        ))
        // Still the same editable revision, edited in place.
        patched[CFEP.version] shouldBe 1
        val slots = patched[CFEP.slots].toJsonMapOrEmpty()
        val cfact = slots[CCT.cfactDef].toJsonListOfMaps().single()
        cfact[CCT.description] shouldBe "Ready patched"
        cfact[CCT.group] shouldBe "grp" // merge kept the fields it did not name
        // The untouched slot is carried through unchanged.
        slots[CCT.schemaDef].toJsonListOfMaps().single()[CCT.typeName] shouldBe "$namespace.Shared"

        // A delete removes an entry; a delete of an absent one is a no-op (both in one patch).
        val afterDelete = onlyConfig(u.postData(
            CFEP.bundlePatch,
            mapOf(CFEP.configs to listOf(mapOf(CFEP.name to name, CFEP.edits to listOf(
                    mapOf(CFEP.slot to CCT.cfactDef, GED.action to GedraEditAction.deleteOrNoOp.name, GE.data to mapOf(CCT.name to ready(name))),
                    mapOf(CFEP.slot to CCT.cfactDef, GED.action to GedraEditAction.deleteOrNoOp.name, GE.data to mapOf(CCT.name to "gone")),
                )))),
        ))
        afterDelete[CFEP.slots].toJsonMapOrEmpty().keys shouldContainExactlyInAnyOrder listOf(CCT.schemaDef)
    }

    "revert reopens a published config as a new editable revision (issue #734)" {
        val u = admin()
        val name = "reverttarget"
        val client = u.selfClient()!!
        writeBundle(u, name, "Ready v1")
        onlyConfig(u.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf(name))))[CFEP.published] shouldBe true

        // Revert: a NEW editable revision copied from the published head. The published v1 stays immutable.
        val reverted = u.postData(CFEP.bundleRevert, mapOf(CFEP.name to name))
        reverted[CFEP.version] shouldBe 2
        reverted[CFEP.published] shouldBe false

        // The copy is byte-for-byte the published content until it is edited.
        val bundle = u.getItem(CFEP.bundle, mapOf(CFEP.name to name))
        bundle[CFEP.slots].toJsonMapOrEmpty()[CCT.cfactDef].toJsonListOfMaps().single()[CCT.description] shouldBe "Ready v1"

        // The reopened head is editable: a write lands in place at version 2, not a new version.
        writeBundle(u, name, "Ready v2")[CFEP.version] shouldBe 2

        // The published v1 stays immutable -- the whole point of the safe design. Toggling the client
        // published-only, what it consumes is still v1: version 1, published, with its ORIGINAL content. A revert
        // that un-stamped v1 would leave no published revision to consume here; one that edited it in place would
        // show "Ready v2".
        u.postData(CFEP.publishedOnly, mapOf(CFEP.publishedOnlyField to true))
        try {
            val consumed = GedraConfigService.get(cxt).currentConfigs(cxt, client).single { it.configId.baseId == name }
            consumed.version shouldBe 1
            consumed.isPublished shouldBe true
            consumed.entriesBySlot()[CCT.cfactDef]!!.single()[CCT.description] shouldBe "Ready v1"
        } finally {
            u.postData(CFEP.publishedOnly, mapOf(CFEP.publishedOnlyField to false))
        }

        // Reverting an already-editable head is a no-op -- still version 2, still unpublished.
        val again = u.postData(CFEP.bundleRevert, mapOf(CFEP.name to name))
        again[CFEP.version] shouldBe 2
        again[CFEP.published] shouldBe false
    }

    "reverting a configuration that does not exist is a 404 (issue #734)" {
        admin().expectError(EXC.notFound, CFEP.bundleRevert, args = mapOf(CFEP.name to "nopeconfig"))
    }

    "a patch with an unknown slot is refused" {
        val u = admin()
        writeBundle(u, "patchbadslot", "Ready v1")
        u.expectError(
            EXC.badInput,
            CFEP.bundlePatch,
            mapOf(CFEP.configs to listOf(mapOf(CFEP.name to "patchbadslot", CFEP.edits to listOf(mapOf(CFEP.slot to "cfactDefs", GED.action to GedraEditAction.addOrReplace.name, GE.data to emptyMap<String, Any?>()))))),
        )
    }

    // The runtime's own namespace is out of reach the way every other owner's is (issues #949, #950): a client's
    // config declares into its own `client.<clientId>`, and nowhere else.
    "authoring into core's namespace is refused" {
        val refused = admin().expectError(
            EXC.badInput,
            CFEP.bundleWrite,
            mapOf(CFEP.name to "bad", CFEP.namespaceField to GCFG.globalNamespace, CFEP.slots to emptyMap<String, Any?>()),
        )
        refused[EP.errorMessage].toString() shouldContain "its own namespace"
    }

    "reading a configuration that does not exist is a 404" {
        admin().expectError(EXC.notFound, CFEP.bundle, args = mapOf(CFEP.name to "nope"))
    }

    "an ordinary user cannot reach the config surface" {
        val user = TestUser.create(cxt, "cfguser@example.com")
        // The section gate refuses a non-admin outright.
        user.expectError(EXC.notAuthorized, CFEP.bundles)
        user.expectError(
            EXC.notAuthorized,
            CFEP.bundleWrite,
            mapOf(CFEP.name to "x", CFEP.namespaceField to namespace, CFEP.slots to slots("x", "x")),
        )
    }

    // Issue #1135, through the write gate: a comment where one is declared comes back from the bundle read as it was
    // written; one anywhere else is refused, saying where comments go.
    "a comment is kept where one is declared and refused elsewhere, saying where one goes" {
        val u = admin()
        val name = "commented"
        val schema = mapOf(
            SCH.dComment to "A shared shape.",
            SCH.type to SCT.kObject,
            SCH.properties to mapOf("x" to mapOf(SCH.type to SCT.string)),
            SCH.layout to mapOf(
                SCH.dComment to "Only x, for now.",
                SL.schemaFields to listOf(mapOf(SL.field to "x", SCH.dComment to "Labeled for the reader.", SL.label to "X")),
            ),
        )
        u.postData(
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to name,
                CFEP.namespaceField to namespace,
                CFEP.slots to mapOf(CCT.schemaDef to listOf(mapOf(CCT.typeName to "$namespace.Commented", CCT.schema to schema))),
            ),
        )
        val read = u.getItem(CFEP.bundle, mapOf(CFEP.name to name))[CFEP.slots].toJsonMapOrEmpty()
        read[CCT.schemaDef].toJsonListOfMaps().single()[CCT.schema] shouldBe schema

        val onCfact = mapOf(CCT.name to ready(name), CCT.group to "grp", CCT.description to "d", SCH.dComment to "no", CCT.scope to "form")
        val refused = u.expectError(
            EXC.badInput,
            CFEP.bundleWrite,
            mapOf(CFEP.name to name, CFEP.namespaceField to namespace, CFEP.slots to mapOf(CCT.cfactDef to listOf(onCfact))),
        )
        refused[EP.errorMessage].toString() shouldContain commentRefusedMessage
    }

    "an unknown slot key is refused rather than silently dropped" {
        // A typo'd slot name would be read past by the reassembler and, since a bundle write is authoritative,
        // its intended slot would be deleted. Refused as bad input instead.
        admin().expectError(
            EXC.badInput,
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to "typo",
                CFEP.namespaceField to namespace,
                CFEP.slots to mapOf("cfactDefs" to listOf(mapOf(CCT.name to "x", CCT.group to "g", CCT.description to "d",
                    CCT.scope to "form"))),
            ),
        )
    }

    "a slot whose value is not an array is refused" {
        admin().expectError(
            EXC.badInput,
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to "notarray",
                CFEP.namespaceField to namespace,
                // An object, not an array -- which would coerce to an empty slot and delete it.
                CFEP.slots to mapOf(CCT.cfactDef to mapOf(CCT.name to "x")),
            ),
        )
    }

    "authoring into another client's namespace is refused" {
        // The caller's client is `hub` (a client administrator lands there, issue #805); `publicconfig` belongs
        // to `public`, so the general ownership rule refuses it -- the same rule the reserved-namespace refusal
        // is one case of.
        val u = admin()
        u.selfClient() shouldNotBe CL.public // guard: the test only means something from a client not `public`
        u.expectError(
            EXC.badInput,
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to "hijack",
                CFEP.namespaceField to clientNamespace(CL.public),
                CFEP.slots to mapOf(
                    CCT.cfactDef to listOf(mapOf(CCT.name to "x", CCT.group to "g", CCT.description to "d", CCT.scope to "form")),
                ),
            ),
        )
    }

    "the listing is ordered by recency, most-recently-written first" {
        val u = admin()
        cxt.instanceConfig.clock.freeze()
        // `older` is written first, then the clock advances and `newer` is written -- so by recency `newer`
        // precedes `older`, the opposite of their alphabetical order, which is what tells the two rules apart.
        writeBundle(u, "aaa_older", "older")
        cxt.instanceConfig.clock.advanceBy(5.seconds)
        writeBundle(u, "zzz_newer", "newer")

        val names = u.getItems(CFEP.bundles).map { it[CFEP.name].toOptStr() }
        names.indexOf("zzz_newer") shouldBeLessThan names.indexOf("aaa_older")
        cxt.instanceConfig.clock.unfreeze()
    }
})

/** The one configuration a single-config patch or publish answered with (issue #1352). */
private fun onlyConfig(result: Map<String, Any?>): Map<String, Any?> = result[CFEP.configs].toJsonListOfMaps().single()
