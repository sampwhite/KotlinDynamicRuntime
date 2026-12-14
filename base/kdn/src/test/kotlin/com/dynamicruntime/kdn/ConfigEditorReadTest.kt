package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.user.UADEP
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonListOrEmpty
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.core.spec.style.StringSpec
import io.kotest.core.spec.style.stringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/**
 * The bundle editor page's read (issue #1436): every configuration a client stores, its latest revision with the
 * published one beside it when the latest is a draft over it, and each slot's declared shape; and a bundle read of the
 * published revision alone. A client per case, with a sandbox, so a change is a draft over what is published.
 *
 * Also, since issue #1739, the tests that were `BundleLiveStateTest`, each kept whole below.
 */
class ConfigEditorReadTest : StringSpec({
    include(configEditorReadTests())
    include(bundleLiveStateTests())
})

/** This file's own tests, as the class describes them. */
private fun configEditorReadTests() = stringSpec {
    val cxt = TestInstances.default("configEditor1436")
    val svc = GedraConfigService.get(cxt)

    fun write(client: String, name: String, build: GedraConfigBuilder.() -> Unit) =
        svc.writeConfig(cxt.mkSubContext("setup", client).also { it.userId = 14360L }, gedraConfig(cxt, name, clientNamespace(client), client, build = build))

    /**
     * [client], with a sandbox: its definition in `main`, a trait in `traits`, both published. Returns its administrator,
     * signed in to the sandbox, where a client with one is changed (issue #1824): each call acts on the client's configuration.
     */
    fun defineClient(client: String): TestUser {
        write(client, "main") {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), sandbox = true,
                ),
            )
        }
        write(client, "traits") {
            trait("MemoEntry", "memo", setOf(GedraDataType.formDoc), "A memo.") { property("text", "What it says.") }
        }
        svc.publish(cxt.mkSubContext("setup", client).also { it.userId = 14360L }, listOf("main", "traits").map { GedraId.of(GedraConfigType.configDoc, client, it) })
        GedraConfigReload.reloadClient(cxt, client)
        return TestUser.create(cxt, "chief@$client.test", level = ROLE.admin, userClient = client)
            .also { it.postData(AEP.openSandbox, emptyMap()) }
    }

    /** Changes `memo`'s description in a draft over the published `traits`. */
    fun draftMemo(admin: TestUser) {
        val memo = admin.getItem(CFEP.bundle, mapOf(CFEP.name to "traits"))[CFEP.slots].toJsonMapOrEmpty()[CCT.traitDef]
            .toJsonListOfMaps().single()
        admin.postData(
            CFEP.bundlePatch,
            mapOf(
                CFEP.configs to listOf(
                    mapOf(
                        CFEP.name to "traits",
                        CFEP.edits to listOf(
                            mapOf(CFEP.slot to CCT.traitDef, GED.action to GedraEditAction.addOrReplace.name, GE.data to memo + (CCT.description to "Drafted.")),
                        ),
                    ),
                ),
            ),
        )
    }

    fun memoDescription(bundle: Map<String, Any?>): Any? =
        bundle[CFEP.slots].toJsonMapOrEmpty()[CCT.traitDef].toJsonListOfMaps().single()[CCT.description]

    "the editor answers each configuration's latest revision, the published one beside a draft, and every slot's shape" {
        val admin = defineClient("editor1436")
        draftMemo(admin)

        val editor = admin.getItem(CFEP.editor)
        val byName = editor[CFEP.configs].toJsonListOfMaps().associateBy { it[CFEP.name] }
        byName.keys shouldBe setOf("main", "traits")
        // `traits` has a draft over its published revision: both are there.
        val traits = byName.getValue("traits")
        traits[CFEP.revisionLatest].toJsonMapOrEmpty().let {
            it[CFEP.version] shouldBe 2L
            it[CFEP.published] shouldBe false
            memoDescription(it) shouldBe "Drafted."
        }
        traits[CFEP.revisionPublished].toJsonMapOrEmpty().let {
            it[CFEP.version] shouldBe 1L
            memoDescription(it) shouldBe "A memo."
        }
        // `main` is published as it stands: its latest is the published revision, so nothing stands beside it.
        (CFEP.revisionPublished in byName.getValue("main")) shouldBe false

        // Every slot, its entry type and key fields, with the types behind them.
        val slotTypes = editor[CFEP.slotTypes].toJsonMapOrEmpty()
        slotTypes.keys shouldContainAll listOf(CCT.clientDef, CCT.traitDef, CCT.workflowDef, CCT.schemaDef, CCT.fileRefDef)
        val defs = editor[SCH.dDefs].toJsonMapOrEmpty()
        slotTypes.values.map { it.toString() }.filterNot { it in defs } shouldBe emptyList()
        editor[CFEP.slotKeys].toJsonMapOrEmpty()[CCT.traitDef].toJsonListOfStrings() shouldBe listOf(CCT.traitId)
        editor[CFEP.slotKeys].toJsonMapOrEmpty()[CCT.clientDef].toJsonListOfStrings() shouldBe emptyList()
    }

    "the editor gives each entry's stamp, which an edit then says it read, and a second edit on the same stamp is stale" {
        val admin = defineClient("stamps1460")
        fun stamps() = admin.getItem(CFEP.editor)[CFEP.configs].toJsonListOfMaps().single { it[CFEP.name] == "traits" }[CFEP.latestStamps]
            .toJsonMapOrEmpty()[CCT.traitDef].toJsonListOrEmpty()
        val read = stamps().single()
        read.shouldNotBeNull()
        val memo = admin.getItem(CFEP.bundle, mapOf(CFEP.name to "traits"))[CFEP.slots].toJsonMapOrEmpty()[CCT.traitDef].toJsonListOfMaps().single()
        fun patch(description: String) = mapOf(
            CFEP.configs to listOf(
                mapOf(
                    CFEP.name to "traits",
                    CFEP.edits to listOf(
                        mapOf(
                            CFEP.slot to CCT.traitDef, GED.action to GedraEditAction.addOrReplace.name,
                            GE.data to memo + (CCT.description to description), CFEP.expectUpdatedAt to read,
                        ),
                    ),
                ),
            ),
        )
        // The stamp as read is the entry's: the edit goes ahead, and the entry is stamped anew.
        admin.postData(CFEP.bundlePatch, patch("First."))
        (stamps().single() == read) shouldBe false
        // Saying it read the old one again is refused, naming the entry.
        val refused = admin.expectError(EXC.conflict, CFEP.bundlePatch, patch("Second."))
        refused[EP.extraData].toJsonMapOrEmpty()[CFEP.conflicts].toJsonListOfMaps().single()[CFEP.key] shouldBe mapOf(CCT.traitId to "memo")
    }

    "a bundle read answers the published revision when asked, and says when there is none" {
        val admin = defineClient("published1436")
        draftMemo(admin)
        memoDescription(admin.getItem(CFEP.bundle, mapOf(CFEP.name to "traits"))) shouldBe "Drafted."
        memoDescription(admin.getItem(CFEP.bundle, mapOf(CFEP.name to "traits", CFEP.revision to CFEP.revisionPublished))) shouldBe "A memo."

        // A configuration made since, and never published, has no published revision.
        admin.postData(
            CFEP.bundleWrite,
            mapOf(
                CFEP.name to "extra", CFEP.namespaceField to clientNamespace("published1436"),
                CFEP.slots to mapOf(CCT.cfactDef to listOf(mapOf(CCT.name to "ready", CCT.group to "flags", CCT.description to "Ready.",
                    CCT.scope to "form"))),
            ),
        )
        admin.expectError(EXC.notFound, CFEP.bundle, args = mapOf(CFEP.name to "extra", CFEP.revision to CFEP.revisionPublished))
    }

    "an administrator of every client reads any client's editor" {
        val client = "across1436"
        defineClient(client)
        val operator = TestUser.createFullAdmin(cxt, "editor@op1436.test")
        operator.getItem(ACEP.editor, mapOf(CFEP.client to client))[CFEP.configs].toJsonListOfMaps()
            .map { it[CFEP.name] }.toSet() shouldBe setOf("main", "traits")
    }
}

/**
 * What the client detail's configuration table reads to say whether a bundle's latest revision is live (issue #1001):
 * the bundles summary's latest *published* version beside the latest version, and the overview row's tier.
 */
private fun bundleLiveStateTests() = stringSpec {
    val cxt = TestInstances.default("bundleLive1001")
    val svc = GedraConfigService.get(cxt)

    "the summary names the published version under a draft, and the overview row the client's tier" {
        val client = "bundlelive"
        val setup = cxt.mkSubContext("setup", client).also { it.userId = 10010L }
        fun write(name: String) = svc.writeConfig(
            setup,
            gedraConfig(cxt, "main", clientNamespace(client), client) {
                defineClient(
                    ClientDef(
                        clientId = client, name = name, usageType = ClientUsageType.dev,
                        audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                    ),
                )
            },
        )
        write("First")
        svc.publish(setup, listOf(GedraId.of(GedraConfigType.configDoc, client, "main")))
        write("Second")
        GedraConfigReload.reloadClient(cxt, client)
        val admin = TestUser.create(cxt, "chief@$client.test", level = ROLE.admin, userClient = client)

        val main = admin.getItems(CFEP.bundles).single { it[CFEP.name] == "main" }
        main[CFEP.version] shouldBe 2
        main[CFEP.published] shouldBe false
        main[CFEP.publishedVersion] shouldBe 1

        fun row() = admin.getItems(UADEP.clientsOverview).single { it[CLD.clientId] == client }
        row()[CLD.publishedOnly] shouldBe false
        row()[CLD.staticHere] shouldBe false
        svc.setPublishedOnly(setup, client, true)
        row()[CLD.publishedOnly] shouldBe true

        // Published, the latest is its own published version.
        onlyConfig(admin.postData(CFEP.bundlePublish, mapOf(CFEP.names to listOf("main"))))[CFEP.publishedVersion] shouldBe 2
    }
}

// Declared with what was `BundleLiveStateTest`.
/** The one configuration a single-config patch or publish answered with (issue #1352). */
private fun onlyConfig(result: Map<String, Any?>): Map<String, Any?> = result[CFEP.configs].toJsonListOfMaps().single()
