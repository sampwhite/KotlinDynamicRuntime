package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.gedraConfigToEntries
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toOptLong
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A write is refused when a trial reload of its client would find a problem the client did not already have (issue
 * #843): stored configuration is strict at write, where a person is at the keyboard to fix it, and forgiving once
 * stored. Before, a write only checked that the rows reassembled, so B3 (an unregistered options source) and B4 (an
 * unknown included trait) were stored without complaint and surfaced only at load.
 *
 * Driven over the `/admin` config endpoints, which is where the trial runs. The instance is at the forgiving
 * stored-config mode so a deliberately flawed config can be *seeded* through the service (which does not trial) to
 * show that a pre-existing problem does not block an unrelated write.
 */
class GedraConfigWriteTrialTest : StringSpec({

    val cxt = TestInstances.storedConfigWarn("cfgTrial")
    val admin = TestUser.createFullAdmin(cxt, "chief@trial843.test")

    fun clientDef(client: String, includedTraits: List<String> = emptyList()) = ClientDef(
        clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
        enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = includedTraits,
    )

    fun config(client: String, name: String, build: GedraConfigBuilder.() -> Unit): GedraConfig =
        gedraConfig(cxt, name, clientNamespace(client), client, build = build)

    /** The admin bundle-write request for [config]. */
    fun writeBody(config: GedraConfig): Map<String, Any?> = mapOf(
        CFEP.client to config.gedraId.client, CFEP.name to config.name, CFEP.namespaceField to config.namespace,
        CFEP.slots to gedraConfigToEntries(config),
    )

    /** How many bundles [client] has stored: none when the client has no stored configuration at all, a 404. */
    fun stored(client: String): Int {
        val env = admin.client.sendJsonGetRequest(ACEP.bundles, mapOf(CFEP.client to client))
        if (env[EP.status].toOptLong() == EXC.notFound.toLong()) return 0
        return env[EP.items].toJsonListOfMaps().size
    }

    /** A config holding [client]'s definition and the traits [traitIds] -- for another config to collect. */
    fun defs(client: String, vararg traitIds: String) = config(client, "defs") {
        defineClient(clientDef(client))
        for ((i, traitId) in traitIds.withIndex()) {
            trait("DefsEntry$i", traitId, setOf(GedraDataType.formDoc), "A trait another config collects.") {
                property("text", "Text.")
            }
        }
    }

    /** A config of [client]'s holding one workflow that collects [traitId]; with none, an empty config. */
    fun flow(client: String, traitId: String?) = config(client, "flow") {
        if (traitId != null) {
            workflow("collect", WfEntry.creation) {
                task("only", "Only") {
                    trait(traitId)
                    save("create", "Create")
                }
            }
        }
    }

    fun publish(client: String, name: String) =
        admin.postData(ACEP.bundlePublish, mapOf(CFEP.client to client, CFEP.names to listOf(name)))

    fun setPublishedOnly(client: String, value: Boolean) =
        admin.postData(ACEP.publishedOnly, mapOf(CFEP.client to client, CFEP.publishedOnlyField to value))

    "an unregistered options source is refused at write, and nothing is stored (B3)" {
        val client = "trial843src"
        val bad = config(client, "main") {
            defineClient(clientDef(client))
            type("Pick") {
                type = SCT.kObject
                property("pick", "From nowhere.") { optionsSource("noSuchOptionsSource843") }
            }
        }
        val refused = admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(bad))
        refused[EP.errorMessage].toString() shouldContain "noSuchOptionsSource843"
        stored(client) shouldBe 0
    }

    // A client's own names are bare (issue #921): the rooted form is the global side's, so a client declaring one
    // is refused at the write, where a person is at the keyboard, with the rule named.
    "a client config declaring a rooted trait id is refused at write, naming the rule" {
        val client = "trial921root"
        val bad = config(client, "main") {
            defineClient(clientDef(client))
            trait("KdrNoteEntry", "kdr:note", setOf(GedraDataType.formDoc), "Not the client's to name.") {
                property("text", "Text.")
            }
        }
        val refused = admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(bad))
        refused[EP.errorMessage].toString() shouldContain "A client's own trait id may not hold ':'"
        stored(client) shouldBe 0
    }

    // A client declares into its own namespace (issue #949). The write names the rule, since whoever wrote it is at
    // the keyboard; nothing is stored.
    "a client config declaring outside its own namespace is refused at write, naming the rule" {
        val client = "trial949ns"
        val bad = gedraConfig(cxt, "main", "elsewhere949", client) { defineClient(clientDef(client)) }
        val refused = admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(bad))
        refused[EP.errorMessage].toString() shouldContain "its own namespace, 'client.$client'"
        stored(client) shouldBe 0
    }

    // A dotted declaration is taken as written -- right for a reference, wrong for a declaration -- so a new type
    // could otherwise be declared into somebody else's namespace. Refused at the write by the trial; dropped, with
    // an issue, when it is already stored.
    "a new type declared into another owner's namespace is refused at write, and dropped when stored" {
        val client = "trial949escape"
        fun escaping() = config(client, "main") {
            defineClient(clientDef(client))
            type("Own") { type = SCT.kObject; property("x", "Kept.") }
            type("other949.Escaped") { type = SCT.kObject; property("x", "Not this client's to place.") }
        }
        admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(escaping()))[EP.errorMessage].toString() shouldContain
            "outside its own namespace"
        // Seeded through the service, which does not trial, as a hand edit or a restore would put it there.
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("seed949", client).also { it.userId = 9490L }, escaping())
        val reload = GedraConfigReload.reloadClient(cxt, client)
        reload.issues.single { "other949.Escaped" in it.message }.message shouldContain "outside its own namespace"
        val types = SchemaService.get(cxt).storeFor(client).types.keys
        types shouldContain "${clientNamespace(client)}.Own"
        types shouldNotContain "other949.Escaped"
    }

    "an included trait that does not exist is refused at write (B4)" {
        val client = "trial843inc"
        val bad = config(client, "main") { defineClient(clientDef(client, includedTraits = listOf("noSuchTrait843"))) }
        admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(bad))[EP.errorMessage].toString() shouldContain
            "noSuchTrait843"
        stored(client) shouldBe 0
    }

    "a sound config is written as before" {
        val client = "trial843ok"
        val good = config(client, "main") {
            defineClient(clientDef(client))
            trait("OkEntry", "${client}Trait", setOf(GedraDataType.formDoc), "A sound trait.") {
                property("text", "Text.")
            }
        }
        admin.postData(ACEP.bundleWrite, writeBody(good))
        stored(client) shouldBe 1
    }

    "a patch that would introduce a problem is refused, and the stored revision stands" {
        val client = "trial843patch"
        admin.postData(ACEP.bundleWrite, writeBody(config(client, "main") { defineClient(clientDef(client)) }))
        val refused = admin.expectError(
            EXC.badInput, ACEP.bundlePatch,
            mapOf(CFEP.client to client, CFEP.configs to listOf(mapOf(CFEP.name to "main", CFEP.edits to listOf(
                    mapOf(
                        CFEP.slot to CCT.cfactDef, GED.action to GedraEditAction.addOrMerge.name,
                        GE.data to mapOf(
                            CCT.name to CDF.coreDetailsComplete, CCT.group to "trial843", CCT.description to "Redeclared.",
                            CCT.scope to "form",
                        ),
                    ),
                )))),
        )
        refused[EP.errorMessage].toString() shouldContain CDF.coreDetailsComplete
        val bundle = admin.getItem(ACEP.bundle, mapOf(CFEP.client to client, CFEP.name to "main"))
        (bundle[CFEP.slots] as Map<*, *>).containsKey(CCT.cfactDef) shouldBe false
    }

    // A problem the client already has -- here a stored config seeded without a trial and forgiven at load -- does
    // not block a write that adds nothing new, or fixing one of two broken configs would be refused over the other.
    "a problem the client already has does not block an unrelated write" {
        val client = "trial843pre"
        val seeded = config(client, "broken") {
            defineClient(clientDef(client))
            type("Pick") {
                type = SCT.kObject
                property("pick", "From nowhere.") { optionsSource("noSuchOptionsSource843b") }
            }
        }
        val writer: KdrCxt = cxt.mkSubContext("trialSeed", client).also { it.userId = 8430L }
        GedraConfigService.get(cxt).writeConfig(writer, seeded)
        GedraConfigReload.reloadClient(cxt, client).issues.size shouldBe 1

        val unrelated = config(client, "extra") {
            trait("ExtraEntry", "${client}Extra", setOf(GedraDataType.formDoc), "Another trait.") {
                property("text", "Text.")
            }
        }
        admin.postData(ACEP.bundleWrite, writeBody(unrelated))
        stored(client) shouldBe 2
    }

    // A client's definition is spread across its configs, so a write is judged against the others **as stored** --
    // not as this node last loaded them. Nothing here reloads between the writes.
    "a write is judged against the client's other stored configs, reloaded or not" {
        val client = "trial843set"
        admin.postData(ACEP.bundleWrite, writeBody(defs(client, "${client}Topic")))
        // Sound only because the stored (never loaded) 'defs' declares the trait.
        admin.postData(ACEP.bundleWrite, writeBody(flow(client, "${client}Topic")))
        // And dropping the trait is refused, since the stored 'flow' still collects it.
        val refused = admin.expectError(EXC.badInput, ACEP.bundleWrite, writeBody(defs(client)))
        refused[EP.errorMessage].toString() shouldContain "collects the trait '${client}Topic'"
        stored(client) shouldBe 2
    }

    // An import writes each client's bundles in one transaction and judges them as one set: bundles sound only
    // together are taken in any order, and a client whose set is unsound keeps none of it -- without stopping the
    // other clients in the same import.
    "an import judges each client's bundles as a set, all or nothing" {
        val good = "trial843impa"
        val bad = "trial843impb"
        val result = admin.postData(
            ACEP.import,
            mapOf(
                ACEP.bundlesField to listOf(
                    // The workflow comes first, before the trait it collects is declared.
                    writeBody(flow(good, "${good}Topic")), writeBody(defs(good, "${good}Topic")),
                    writeBody(flow(bad, "${bad}Missing")), writeBody(defs(bad, "${bad}Topic")),
                ),
            ),
        )
        result[ACEP.written].toJsonListOfMaps().map { it[CFEP.client] }.toSet() shouldBe setOf(good)
        val failures = result[ACEP.failures].toJsonListOfMaps()
        failures.filter { it[CFEP.client] == bad }.map { it[CFEP.name] }.toSet() shouldBe setOf("flow", "defs")
        stored(good) shouldBe 2
        stored(bad) shouldBe 0
    }

    // For a published-only client, a write is judged with its other drafts (so a change spanning two configs can be
    // staged), and **publishing** is judged against what the client would then run.
    "publishing for a published-only client is judged against the published set" {
        val client = "trial843pub"
        admin.postData(ACEP.bundleWrite, writeBody(defs(client, "${client}Topic")))
        admin.postData(ACEP.bundleWrite, writeBody(flow(client, "${client}Topic")))
        publish(client, "defs")
        publish(client, "flow")
        setPublishedOnly(client, true)

        // Drafts that drop the workflow and then the trait: sound together.
        admin.postData(ACEP.bundleWrite, writeBody(flow(client, null)))
        admin.postData(ACEP.bundleWrite, writeBody(defs(client)))
        // Publishing 'defs' first would leave the published 'flow' collecting a trait nobody declares.
        admin.expectError(EXC.badInput, ACEP.bundlePublish, mapOf(CFEP.client to client, CFEP.names to listOf("defs")))
        publish(client, "flow")
        publish(client, "defs")
    }

    // Switching tiers swaps which of a client's revisions it runs, so the switch is judged against that set.
    "switching a client to published-only is judged against its published set" {
        val client = "trial843tier"
        admin.postData(ACEP.bundleWrite, writeBody(defs(client, "${client}Topic")))
        publish(client, "defs")
        admin.postData(ACEP.bundleWrite, writeBody(flow(client, "${client}Topic")))
        publish(client, "flow")
        // 'flow' moves to a second trait that only the latest 'defs' declares, and is published while 'defs' is
        // not -- which the latest tier allows, since what it runs is the latest set.
        admin.postData(ACEP.bundleWrite, writeBody(defs(client, "${client}Topic", "${client}Other")))
        admin.postData(ACEP.bundleWrite, writeBody(flow(client, "${client}Other")))
        publish(client, "flow")
        // Published, 'flow' collects a trait only the unpublished 'defs' declares.
        admin.expectError(
            EXC.badInput, ACEP.publishedOnly, mapOf(CFEP.client to client, CFEP.publishedOnlyField to true),
        )
        publish(client, "defs")
        setPublishedOnly(client, true)
    }
})
