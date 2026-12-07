package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientConfigIssues
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GCI
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.FTypeService
import com.dynamicruntime.common.gedra.GedraConfigBuilder
import com.dynamicruntime.common.gedra.GedraConfigIssue
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigTrial
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.gedraConfigToEntries
import com.dynamicruntime.common.gedra.toWireMap
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchLayoutBuilder
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * An optional trait whose data requires a field outside a gate, or whose workflow's form does (issue #1948): warned about
 * where a task's list or a form type's lists it, when the configuration is written and when it is loaded, and kept as
 * written. A gated trait, a keyed trait's key, and a field a counter fills are not warned about. Over the shared
 * instance, a client per scenario.
 */
class OptionalTraitWarningTest : StringSpec({
    val cxt = TestInstances.default("optionalTrait1948")
    fun asClient(client: String): KdrCxt = cxt.mkSubContext("optionalTrait", client).also { it.userId = 19480L }

    /**
     * A client with four traits, each listed as optional by a creation task and by a form type: `plain`, which requires a
     * field outside a gate; `gated`, whose field is required only on yes; `keyed`, which requires only its key; and
     * `numbered`, which requires only a field its counter fills. [required] lists `plain` as required instead, and without
     * [creation] the creation task is left for [more] to declare, since a client has one.
     */
    fun config(
        client: String,
        required: Boolean = false,
        creation: Boolean = true,
        more: GedraConfigBuilder.() -> Unit = {},
    ): GedraConfig =
        gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local), includedTraits = listOf(GT.name),
                ),
            )
            trait("PlainEntry", "plain", setOf(GedraDataType.formDoc), "A trait requiring a field.") {
                property("amount", "How much.", required = true) { type = SCT.integer }
                property("note", "A note.")
            }
            trait("GatedEntry", "gated", setOf(GedraDataType.formDoc), "A gated trait.") {
                property("hasAmount", "Whether there is an amount.") { type = SCT.boolean }
                property("amount", "How much; given exactly when there is one.") { type = SCT.integer }
                presentWhen("amount", on = "hasAmount", value = true)
            }
            trait("KeyedEntry", "keyed", setOf(GedraDataType.formDoc), "A keyed trait.") {
                property("code", "Which one.", required = true)
                property("note", "A note.")
                primaryKey("code")
            }
            counter("ids", "N-", digits = 3, description = "Numbers the forms.")
            trait("NumberedEntry", "numbered", setOf(GedraDataType.formDoc), "A numbered trait.") {
                property("number", "Its number, from the counter.", required = true) { counter = "ids" }
            }
            if (creation) workflow("make", WfEntry.creation) {
                task("start", "Start") {
                    trait("plain", required = required)
                    trait("gated", required = false)
                    trait("keyed", required = false)
                    trait("numbered", required = false)
                    save("create", "Create", WfSaveKind.create)
                }
            }
            ftype("job", "Job", mayLeave = true) {
                trait("plain", required = required)
                trait("gated", required = false)
                trait("keyed", required = false)
            }
            more()
        }

    /** [client]'s configuration written -- refused if its trial finds a problem -- and loaded. */
    fun writeAndLoad(client: String, config: GedraConfig): List<GedraConfigIssue> {
        GedraConfigService.get(cxt).writeConfig(asClient(client), config, trial = true)
        return GedraConfigReload.reloadClient(cxt, client).issues
    }

    "an optional trait requiring a field outside a gate is warned about, by its task and its form type, and kept" {
        val client = "optwarn1"
        val config = config(client)
        // At write: its trial refuses nothing, and finds the two warnings.
        val issues = writeAndLoad(client, config)
        GedraConfigTrial.trial(cxt, client)
            .map { it.elementKind to it.warning } shouldContainExactlyInAnyOrder listOf("workflow" to true, "ftype" to true)

        // At load: the same two, kept on the client with its other issues, and nothing else.
        issues.size shouldBe 2
        ClientConfigIssues.get(cxt).issuesFor(client).size shouldBe 2
        val (task, type) = issues.partition { it.elementKind == "workflow" }.let { it.first.single() to it.second.single() }
        task.warning shouldBe true
        task.message shouldContain "lists the trait 'plain' as optional in task 'start', but its data requires the field 'amount'"
        type.message shouldContain "Form type 'job' of client '$client'"
        type.message shouldContain "lists the trait 'plain' as optional, but its data requires the field 'amount'"
        task.degradedTo shouldBe "Kept as written; this is a warning."
        task.toWireMap()[GCI.warning] shouldBe true

        // Kept: the workflow and the form type are there as written.
        WorkflowService.get(cxt).forClient(client).workflow("make")?.def?.tasks?.single()?.traits?.map { it.traitId } shouldBe
            listOf("plain", "gated", "keyed", "numbered")
        FTypeService.get(cxt).forClient(client)["job"]?.traits?.map { it.traitId } shouldBe listOf("plain", "gated", "keyed")
    }

    "a trait listed as required is not warned about" {
        val client = "optwarn2"
        writeAndLoad(client, config(client, required = true)).shouldBeEmpty()
    }

    "a global trait is judged as the client has it" {
        val client = "optwarn3"
        val issues = writeAndLoad(
            client,
            config(client, required = true) {
                workflow("details", WfEntry.coreDetails) {
                    task("edit", "Edit") {
                        trait(GT.name, required = false)
                        save("save", "Save", WfSaveKind.edit)
                    }
                }
            },
        )
        issues.single().message shouldContain
            "lists the trait '${GT.name}' as optional in task 'edit', but its data requires the field 'name'"
    }

    /** [client]'s issues, its creation task listing `gated` as optional, its form requiring [field] of it. */
    fun formRequiring(client: String, field: String): List<GedraConfigIssue> {
        val gatedData = "${clientNamespace(client)}.${traitDataTypeName("GatedEntry")}"
        val layout = SchLayoutBuilder(null).apply { field(field, required = true) }.build()
        return writeAndLoad(
            client,
            config(client, required = true, creation = false) {
                workflow("ask", WfEntry.creation) {
                    alterType(gatedData, mapOf(SCH.layout to layout))
                    task("start", "Start") {
                        trait("gated", required = false)
                        save("create", "Create", WfSaveKind.create)
                    }
                }
            },
        )
    }

    "a field the workflow's form requires is warned about" {
        // The gate's own question, required by the form: an untouched entry fails it.
        val warning = formRequiring("optwarn4", "hasAmount").single()
        warning.warning shouldBe true
        warning.elementId shouldBe "ask"
        warning.message shouldContain "lists the trait 'gated' as optional in task 'start', but the workflow's form requires " +
            "the field 'hasAmount'."
        warning.message shouldContain "Make the trait required in task 'start', or drop the form's requirement of it."
    }

    "a gated field the workflow's form requires is not warned about" {
        // Withdrawn by the schema while the gate is unanswered, so the form asks it of no untouched entry.
        formRequiring("optwarn5", "amount").shouldBeEmpty()
    }

    "an import reports a warning as no failure, and the client keeps it" {
        val client = "optwarn6"
        val admin = TestUser.createFullAdmin(cxt, "chief@optwarn1948.test")
        val config = config(client)
        val bundle = mapOf(
            CFEP.client to client, CFEP.name to config.name, CFEP.namespaceField to config.namespace,
            CFEP.slots to gedraConfigToEntries(config),
        )
        val result = admin.postData(ACEP.import, mapOf(ACEP.bundlesField to listOf(bundle)))
        result[ACEP.failures].toJsonListOfMaps().shouldBeEmpty()
        result[ACEP.reloaded].toJsonListOfStrings() shouldBe listOf(client)
        ClientConfigIssues.get(cxt).issuesFor(client).map { it.warning } shouldBe listOf(true, true)
    }
})
