package com.dynamicruntime.kdn

import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.CLD
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientConfigIssues
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GC
import com.dynamicruntime.common.gedra.GCEL
import com.dynamicruntime.common.gedra.GCFG
import com.dynamicruntime.common.gedra.GCT
import com.dynamicruntime.common.gedra.GD
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GID
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.StateTraitClass
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.gedraConfigTopic
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.sql.PF
import com.dynamicruntime.common.sql.SqlStmtUtil
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.sql.SqlTopicUtil
import com.dynamicruntime.common.startup.BootCheckMode
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.core.spec.style.stringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A client's configuration reaches no other client's (issue #873). Two ways it could, closed here:
 *
 * - **State traits.** State is global -- one set, declared by components, the same for every client -- so a
 *   client's config may not declare one: it would join every client's state, and point the global state union at a
 *   type only that client has. A source config's is refused outside production and dropped in it; a stored config
 *   has no slot for one, and a row still carrying the old slot loads without it.
 * - **A `global`-owned stored row.** The write refuses one; a load, which a restore or a hand edit can reach without
 *   a write, now drops it too rather than folding it into the configuration every client shares.
 *
 * Also, since issue #1739, the tests that were `ClientRefBoundaryTest`, each kept whole below.
 */
class ClientConfigIsolationTest : StringSpec({
    include(clientConfigIsolationTests())
    include(clientRefBoundaryTests())
})

/** This file's own tests, as the class describes them. */
private fun clientConfigIsolationTests() = stringSpec {

    val warn = mapOf(GCFG.storedCheckEnvVar.name to BootCheckMode.warn.name)

    "outside production a client's source config declaring a state trait refuses the boot" {
        val failure = shouldThrow<KdrException> {
            // Its own instance (issue #1075): the boot itself is under test: ClientStateComponent is expected to refuse
            // it.
            Startup.mkTestBootCxt(
                "isoStateUnit", "isoStateUnitTest", additionalComponents = listOf(ClientStateComponent()),
            )
        }
        failure.message.shouldNotBeNull() shouldContain "state trait '${ClientStateComponent.stateTraitId}'"
    }

    "in production a client's state trait is dropped, and the rest of its config stands" {
        // Its own instance (issue #1075): a production boot with ClientStateComponent: what that boot keeps and drops
        // is under test.
        val cxt: KdrCxt = Startup.mkBootCxt(
            "isoStateProd", "isoStateProdTest",
            Startup.realNodeOverlay(ENV.prod),
            additionalComponents = listOf(ClientStateComponent()),
        )
        val schema = SchemaService.get(cxt)
        schema.gedraStateTraits().map { it.traitId }.contains(ClientStateComponent.stateTraitId) shouldBe false
        schema.storeFor(ClientStateComponent.client).types
            .containsKey("${ClientStateComponent.namespace}.IsoNoteEntry") shouldBe true
        val issue = ClientConfigIssues.get(cxt).issuesFor(ClientStateComponent.client).single()
        issue.elementKind shouldBe GCEL.type
        issue.elementId shouldBe "${ClientStateComponent.namespace}.IsoStateEntry"
    }

    "a bundle write naming a state-trait slot is refused as an unknown slot" {
        val cxt = TestInstances.default("isoSlot")
        val admin = TestUser.createFullAdmin(cxt, "chief@iso873.test")
        val refused = admin.expectError(
            EXC.badInput, ACEP.bundleWrite,
            mapOf(
                CFEP.client to "iso873slot", CFEP.name to "main", CFEP.namespaceField to clientNamespace("iso873slot"),
                CFEP.slots to mapOf("stateTraitDef" to listOf(mapOf("traitId" to "iso873State"))),
            ),
        )
        refused[EP.errorMessage].toString() shouldContain "Unknown config slot(s): stateTraitDef"
    }

    // Both rows are planted with SQL, as a restore or a hand edit would leave them, and read by a restart -- the
    // boot load reads the table directly.
    "a load drops a global-owned row, and ignores a slot it does not read, saying so" {
        val db = mapOf("KDR_DB_NAME" to "clientIsolation_restart", "KDR_LOAD_STORED_CONFIG" to "true")
        val client = "iso873"
        // Its own instance (issue #1075): the first of two boots over its own database (`KDR_DB_NAME`); the restart
        // below reads what it leaves.
        val first = Startup.mkTestBootCxt("iso1", "clientIsolation1", db + warn)
        val writer = first.mkSubContext("isoWrite", client).also { it.userId = 8730L }
        val svc = GedraConfigService.get(first)
        val main = svc.writeConfig(writer, isoConfig(first, client, "main") {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            cfact("iso873Own", "iso", "The client's own.", scope = CScope.form)
        })
        val rogue = svc.writeConfig(writer, isoConfig(first, client, "rogue") { cfact("iso873Rogue", "iso", "Rogue.",
            scope = CScope.form) })

        val sqlCxt = SqlTopicService.mkSqlCxt(first, gedraConfigTopic)
        val table = first.getGlobalSchema().tables.getValue(GCT.gedraConfig)
        sqlCxt.sqlDb.withSession(first) {
            // The client's row gains a retired state-trait slot.
            val plantSlot = SqlStmtUtil.prepareSql(
                sqlCxt, "plantIsoSlot", table.columns,
                "update t:${GCT.gedraConfig} set c:${GC.data} = :${GC.data}, c:${PF.updatedAt} = :${PF.updatedAt} " +
                    "where c:${GC.gedraId} = :${GC.gedraId}",
            )
            val stateEntry = mapOf(GE.traitId to "stateTraitDef", GE.data to mapOf("traitId" to "iso873State"))
            sqlCxt.sqlDb.executeStatement(
                first, plantSlot,
                mapOf(
                    GC.gedraId to main.gedraId.fullId,
                    GC.data to mapOf(GD.entries to main.entries + stateEntry, GC.namespace to clientNamespace(client)),
                    PF.updatedAt to SqlTopicUtil.nextUpdatedAt(first, main.updatedAt),
                ),
            ) shouldBe 1
            // The 'rogue' row is moved to the runtime's own client.
            val globalClass = GedraId.of(GedraConfigType.configDoc, GID.globalClient, "rogue")
            val plantOwner = SqlStmtUtil.prepareSql(
                sqlCxt, "plantIsoOwner", table.columns,
                "update t:${GCT.gedraConfig} set c:${GC.gedraId} = :newId, c:${GC.configId} = :${GC.configId}, " +
                    "c:${PF.client} = :${PF.client} where c:${GC.gedraId} = :${GC.gedraId}",
            )
            sqlCxt.sqlDb.executeStatement(
                first, plantOwner,
                mapOf(
                    GC.gedraId to rogue.gedraId.fullId, "newId" to globalClass.withRevision(1).fullId,
                    GC.configId to globalClass.fullId, PF.client to GID.globalClient,
                ),
            ) shouldBe 1
        }

        // Its own instance (issue #1075): the restart over the same database, whose boot-time load of the planted rows
        // is under test.
        val restarted = Startup.mkTestBootCxt("iso2", "clientIsolation2", db + warn)
        val issues = ClientConfigIssues.get(restarted)
        issues.issuesFor(client).single().message shouldContain "stateTraitDef"
        SchemaService.get(restarted).cfactsFor(client).names.contains("iso873Own") shouldBe true
        issues.issuesFor(GID.globalClient).single { it.elementId == "gc.cd.global.rogue" }.message shouldContain
            "owned by the '${GID.globalClient}' client"
        SchemaService.get(restarted).cfactsFor(null).names.contains("iso873Rogue") shouldBe false
    }
}

/**
 * A client's config may `$ref` global types and its own, and never another client's -- by construction rather
 * than by a check: a client's own types go into that client's overlays, never the global defs, and a client's
 * schema is the global defs plus its own overlays. So a reference to another client's type has nothing to
 * resolve against, and the write's trial refuses it.
 */
private fun clientRefBoundaryTests() = stringSpec {

    val cxt = TestInstances.default("refBoundary")
    val owner = "refboundaryowner"
    val other = "refboundaryother"

    fun store(client: String, build: GedraConfigBuilder.() -> Unit) {
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            build()
        }
        val writer: KdrCxt = cxt.mkSubContext("refBoundary", client)
        GedraConfigService.get(cxt).writeConfig(writer, config)
        GedraConfigReload.reloadClient(cxt, client)
    }

    // The owner defines a type of its own.
    store(owner) {
        type("Secret") {
            type = SCT.kObject
            property("code", "A code only this client knows about.")
        }
    }

    "a client's config may reference a global type" {
        store(other) {
            trait("GlobalRefEntry", "globalRef", setOf(GedraDataType.formDoc), "Refers to a global type.") {
                property("info", "A client's info.") { ref(CLD.infoTypeQualified) }
            }
        }
    }

    "a client's config referencing another client's type is refused at write" {
        val message = shouldThrow<KdrException> {
            store(other) {
                trait("StealEntry", "steal", setOf(GedraDataType.formDoc), "Refers to another client's type.") {
                    property("secret", "The other client's type.") { ref("${clientNamespace(owner)}.Secret") }
                }
            }
        }.message.shouldNotBeNull()
        message shouldContain "${clientNamespace(owner)}.Secret"
    }
}

// Declared with what was `ClientConfigIsolationTest`.
private fun isoConfig(cxt: KdrCxt, client: String, name: String, build: GedraConfigBuilder.() -> Unit): GedraConfig =
    gedraConfig(cxt, name, clientNamespace(client), client, build = build)

/** A component contributing a client-owned config that declares a state trait beside a data trait. */
class ClientStateComponent : ComponentDefinition {
    override val providerName: String = "clientStateFixture"

    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> = listOf(
        gedraConfig(cxt, "isoState", namespace, client) {
            // A defined client, so it is present and gets a variant (issue #819) -- where its data trait is checked.
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.prod),
                ),
            )
            trait("IsoNoteEntry", "iso873Note", setOf(GedraDataType.formDoc), "A note.") { property("text", "Text.") }
            stateTrait("IsoStateEntry", stateTraitId, setOf(GedraDataType.formDoc), StateTraitClass.asserted) {
                property("by", "Who.")
            }
        },
    )

    @Suppress("ConstPropertyName")
    companion object {
        const val client = "iso873src"
        const val namespace = "client.iso873src"
        const val stateTraitId = "iso873SrcState"
    }
}
