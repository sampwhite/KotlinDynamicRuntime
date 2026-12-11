package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.gedra.report.ReportDefSchema
import com.dynamicruntime.common.gedra.workflow.WfDefSchema
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Trait and config bundles (issue #298).
 *
 * The entry types these produce are exercised end to end once #301's fixture round-trips one, so the shape
 * assertions here are scaffolding. What is not: a config's **identity**, which no entry-carrying endpoint
 * ever shows, and the refusals, which a successful call cannot reach.
 */
class GedraConfigTest : StringSpec({

    val cxt = KdrCxt.mkSimpleCxt("gedraConfig")

    fun coreTraits() = gedraConfig(cxt, "coreTraits", "kdr.core") {
        trait("NameEntry", "name", setOf(GedraDataType.formDoc), "What somebody called this document.") {
            property("name", "What to call it.", required = true) { maxLength = 128 }
        }
    }

    // A config is addressed by the name it was declared under, and that name IS its base id -- deterministic,
    // so code that wants this config can build its id rather than look it up. The identity is the half of
    // this issue no endpoint will ever put on display, which is why it is tested here and not left to #301.
    "a config is identified by its own declared name" {
        val config = coreTraits()
        config.gedraId.fullId shouldBe "gc.cd.global.coreTraits"
        config.name shouldBe "coreTraits"
        config.gedraId.kind shouldBe GedraConfigType.configDoc
        config.gedraId.client shouldBe GID.globalClient
        config.toString() shouldBe "gc.cd.global.coreTraits"
    }

    // The class is the same wherever a config comes from; only this segment of the id differs. Code-declared
    // config is global, and config a client authored will be theirs -- which is exactly the scoping that
    // makes a client's trait collisions their own business (see the discussion on #292).
    "a config can belong to a client rather than to the deployment" {
        val config = gedraConfig(cxt, "expenseTraits", "client.acme", client = "acme") {
            trait("CostCentreEntry", "costCentre", setOf(GedraDataType.formDoc)) {
                property("code", "Which cost centre.", required = true)
            }
        }
        config.gedraId.fullId shouldBe "gc.cd.acme.expenseTraits"
    }

    // A sandbox runs its parent's configuration and owns no stored configuration (issue #927). Every authored config
    // -- source, stored, imported -- is built by `gedraConfig`, so refusing the sandbox as a stored config's owner,
    // and a colon in a declared client id, there is what keeps a sandbox id something only the system makes. Source
    // code may file an overlay under one (issue #940).
    "a sandbox can neither own a stored config nor be defined as a client; source may file an overlay under it" {
        shouldThrow<KdrException> {
            gedraConfig(cxt, "expenseTraits", "acme", client = "acme:sandbox", origin = GedraConfigOrigin.stored) {}
        }.message.shouldNotBeNull() shouldContain "written to 'acme'"
        gedraConfig(cxt, "expenseTraits", "client.acme", client = "acme:sandbox") {}.gedraId.client shouldBe "acme:sandbox"
        val sandboxDef = ClientDef(
            clientId = "acme:sandbox", name = "Acme (sandbox)", usageType = ClientUsageType.dev,
            audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
        )
        shouldThrow<KdrException> { gedraConfig(cxt, "acmeConfig", "acme", client = "acme") { defineClient(sandboxDef) } }
            .message.shouldNotBeNull() shouldContain "holds a colon"
    }

    // A name a base id cannot spell is refused where it is declared, not at whatever later point first tried
    // to address the config. The two rules differ and both are needed: the id's charset admits a leading
    // digit (fine for a minted id), while a config is addressed by name from code and so has to be a legal
    // identifier as well.
    "a config name has to be one an id can carry, and a variable name besides" {
        shouldThrow<KdrException> { gedraConfig(cxt, "core traits", "kdr.core") {} }
            .message.shouldNotBeNull() shouldContain "letters, digits and underscores"
        shouldThrow<KdrException> { gedraConfig(cxt, "9core", "kdr.core") {} }
            .message.shouldNotBeNull() shouldContain "usable as a variable name"
        gedraConfig(cxt, "_internal", "kdr.core") {}.name shouldBe "_internal"
    }

    // Both authoring styles, and the point of having both: a shared data shape declared once and pointed at,
    // beside one written where it is used. The config builder is a schema builder, which is what makes the
    // shared type declarable in the same block.
    "a trait's data can be inlined or referenced, in the same config" {
        val config = gedraConfig(cxt, "coreTraits", "kdr.core") {
            type("NameData") {
                type = SCT.kObject
                property("name", "What to call it.", required = true)
            }
            trait("NameEntry", "name", setOf(GedraDataType.formDoc), dataType = "NameData")
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc)) {
                property("text", "Anything worth writing down.")
            }
        }
        val types = parseSchemaTypes(config.defs)
        types.getValue("kdr.core.NameEntry").properties.getValue(GE.data).refName shouldBe
            "kdr.core.NameData"
        types.getValue("kdr.core.NoteEntry").properties.getValue(GE.data)
            .valueType.properties.keys.toList() shouldContainExactly listOf("text")
        config.traits.keys.toList() shouldContainExactly listOf("name", "note")

        // The trait carries its own data shape (issue #337), so a second manufactured type -- the patch's edit
        // union -- is built from the trait rather than by finding its entry type in the built defs and reading
        // a property off it. Since #379 both authoring styles reach it **as a reference**: a trait's data is
        // always a named type, so that a client can narrow it without restating the generated envelope around
        // it. An author who named their own keeps that name; one who inlined gets the derived one.
        config.traits.getValue("name").dataSchema[SCH.dRef] shouldBe $$"#/$defs/kdr.core.NameData"
        config.traits.getValue("note").dataSchema[SCH.dRef] shouldBe $$"#/$defs/kdr.core.NoteData"
        // ...and the derived type carries the shape that was written inline.
        types.getValue("kdr.core.NoteData").properties.keys.toList() shouldContainExactly listOf("text")
    }

    // The multi-kind case the set exists for. `name` means the same thing on a form document and on workflow
    // data, so it is one trait rather than a `name` and a `wfDataName` -- and the generated type says so.
    "one trait can apply to several kinds" {
        val config = gedraConfig(cxt, "coreTraits", "kdr.core") {
            trait("NameEntry", "name", setOf(GedraDataType.formDoc, GedraDataType.wfData)) {
                property("name", "What to call it.", required = true)
            }
        }
        config.traits.getValue("name").appliesTo shouldContainExactly
            listOf(GedraDataType.formDoc, GedraDataType.wfData)
        config.defs.getValue("kdr.core.NameEntry").toJsonMapOrEmpty()[GE.appliesTo] shouldBe
            listOf("formDoc", "wfData")
    }

    // --- what is refused -----------------------------------------------------

    // Uniqueness across configs is #299's boot check; this is the local half, and it is worth having
    // separately because a duplicate inside one file is a typo rather than a wiring problem, and should be
    // reported as one.
    "a trait id cannot be declared twice in one config" {
        shouldThrow<KdrException> {
            gedraConfig(cxt, "coreTraits", "kdr.core") {
                trait("NameEntry", "name", setOf(GedraDataType.formDoc)) { property("name", "One.") }
                trait("OtherEntry", "name", setOf(GedraDataType.wfData)) { property("name", "Two.") }
            }
        }.message.shouldNotBeNull() shouldContain "declared twice"
    }

    // The failure this one prevents is the quiet kind: `defs` is a map, so the second declaration would
    // simply replace the first and the config would report two traits, one of which no longer had a type of
    // its own.
    "two traits cannot generate the same type" {
        shouldThrow<KdrException> {
            gedraConfig(cxt, "coreTraits", "kdr.core") {
                trait("NameEntry", "name", setOf(GedraDataType.formDoc)) { property("name", "One.") }
                trait("NameEntry", "title", setOf(GedraDataType.formDoc)) { property("title", "Two.") }
            }
        }.message.shouldNotBeNull() shouldContain "silently replace"
    }

    // --- config traits (issue #316) ---------------------------------------------

    // A config trait is a sibling of a data trait, not a widening: it binds to config kinds, and it is filed
    // where the data unions and the patch keying -- every consumer of `traits` -- will never see it.
    "a config trait binds to config kinds and stays out of the data traits" {
        val config = gedraConfig(cxt, "storedConfig", "kdr.core") {
            trait("NameEntry", "name", setOf(GedraDataType.formDoc)) {
                property("name", "The name.", required = true)
            }
            configTrait("ClientDefEntry", "clientDef", setOf(GedraConfigType.configDoc), "A stored client definition.") {
                property("clientId", "Which client.", required = true)
            }
        }
        config.configTraits.keys.toList() shouldContainExactly listOf("clientDef")
        config.traits.keys.toList() shouldContainExactly listOf("name")
        config.stateTraits.isEmpty() shouldBe true
        config.configTraits.getValue("clientDef").appliesTo shouldBe setOf(GedraConfigType.configDoc)
        // The generated entry type says which config kind may carry it, the way a data trait's names its data
        // kinds -- the one place the two bindings meet, as names on a keyword.
        config.defs.getValue("kdr.core.ClientDefEntry").toJsonMapOrEmpty()[GE.appliesTo] shouldBe listOf("configDoc")
        // And it is built by the same machinery: a named data type the entry refers to.
        val types = parseSchemaTypes(config.defs)
        types.getValue("kdr.core.ClientDefEntry").properties.getValue(GE.data).refName shouldBe
            "kdr.core.ClientDefData"
    }

    // One global id space and one namespace of generated types across data, state and config traits, so the
    // refusals a data trait gets, a config trait gets too -- in either order.
    "a config trait cannot reuse a data trait's id, or its generated type, in one config" {
        val byId = shouldThrow<KdrException> {
            gedraConfig(cxt, "c", "kdr.core") {
                trait("NameEntry", "name", setOf(GedraDataType.formDoc)) { property("name", "N.", required = true) }
                configTrait("NameCfgEntry", "name", setOf(GedraConfigType.configDoc)) { property("x", "X.") }
            }
        }
        (byId.message ?: "") shouldContain "declared twice"
        val byType = shouldThrow<KdrException> {
            gedraConfig(cxt, "c", "kdr.core") {
                configTrait("SameEntry", "one", setOf(GedraConfigType.configDoc)) { property("x", "X.") }
                trait("SameEntry", "two", setOf(GedraDataType.formDoc)) { property("y", "Y.") }
            }
        }
        (byType.message ?: "") shouldContain "both generate"
    }

    "a config trait has to apply to some config kind" {
        val ex = shouldThrow<KdrException> {
            gedraConfig(cxt, "c", "kdr.core") {
                configTrait("LostEntry", "lost", emptySet()) { property("x", "X.") }
            }
        }
        (ex.message ?: "") shouldContain "applies to no kind"
    }

    // The traits a stored client configuration is made of -- one slot per field of a GedraConfig (issue #625),
    // so a stored config round-trips faithfully rather than losing what it had no slot for. No task slot: a
    // task lives inside its workflow. No state-trait slot: state is global, and a stored config a client's (#873).
    // And the kernel's list of them (issue #1854), which every place that must know each slot is held to. Theme: #SLTKW.
    "the core config traits declare a slot for every piece of a stored client configuration" {
        val config = coreConfigTraits(cxt)
        withClue("A slot is added to CCT.slots and declared in coreConfigTraits, in the same order") {
            config.configTraits.keys.toList() shouldContainExactly CCT.slots
        }
        config.traits.isEmpty() shouldBe true
        // Keyed as #611/#625 say: workflows by id, schema by type name, the trait/usage slots by trait id,
        // fragments/uiBlocks by their overlay id, cfacts by name, customers by id; the client is single-instance.
        // Each is its slot's data type's `g-primaryKey`, as compiled (issue #1521).
        ConfigSlotShapes.primaryKey(cxt, CCT.clientDef) shouldBe emptyList()
        ConfigSlotShapes.primaryKey(cxt, CCT.customerDef) shouldBe listOf(CUST.customerId)
        ConfigSlotShapes.primaryKey(cxt, CCT.workflowDef) shouldBe listOf(CCT.workflowId)
        ConfigSlotShapes.primaryKey(cxt, CCT.reportDef) shouldBe listOf(CCT.reportId)
        ConfigSlotShapes.primaryKey(cxt, CCT.schemaDef) shouldBe listOf(CCT.typeName)
        ConfigSlotShapes.primaryKey(cxt, CCT.traitDef) shouldBe listOf(CCT.traitId)
        ConfigSlotShapes.primaryKey(cxt, CCT.usageDef) shouldBe listOf(CCT.traitId, CCT.label)
        ConfigSlotShapes.primaryKey(cxt, CCT.fragmentDef) shouldBe listOf(CCT.fileId)
        ConfigSlotShapes.primaryKey(cxt, CCT.uiBlockDef) shouldBe listOf(CCT.blockId)
        ConfigSlotShapes.primaryKey(cxt, CCT.cfactDef) shouldBe listOf(CCT.name)
        // A file ref by its ref id (issue #1153).
        ConfigSlotShapes.primaryKey(cxt, CCT.fileRefDef) shouldBe listOf(CCT.refId)
        // The listing settings are single-instance, as the client is (issue #1599).
        ConfigSlotShapes.primaryKey(cxt, CCT.listingDef) shouldBe emptyList()
        // A counter by its counter id (issue #1849).
        ConfigSlotShapes.primaryKey(cxt, CCT.counterDef) shouldBe listOf(CTR.counterId)
        // An ftype by its id (issue #1902).
        ConfigSlotShapes.primaryKey(cxt, CCT.ftypeDef) shouldBe listOf(FTYPE.ftypeId)
    }

    "the referenced slots point at the canonical shapes, and the schema-doc slots parse their body" {
        val config = coreConfigTraits(cxt)
        // The client and workflow traits *refer to* the canonical types rather than redeclaring them, so this
        // config's types resolve only beside those -- how they are compiled at boot, and what `existingTypes`
        // is for. The client trait names `clientCatalog.WrittenClientInfo` -- the definition as a write must give
        // it (issue #1051) -- not a local copy.
        val canonical = parseSchemaTypes(
            WfDefSchema.defs(cxt) + ReportDefSchema.defs(cxt) + ClientDefSchema.defs(cxt),
        )
        val types = parseSchemaTypes(config.defs, existingTypes = canonical)
        types.getValue("kdr.core.ClientDefEntry").properties.getValue(GE.data).refName shouldBe CLD.writtenInfoTypeQualified
        // A trait declaration stores its data shape as a parsed schema document (the trait-vs-schema line), not
        // the entry types it generates -- and #316's schema slot does the same for a directly-declared type.
        val traitData = types.getValue("kdr.core.TraitDefEntry").properties.getValue(GE.data).valueType
        traitData.properties.getValue(CCT.dataSchema).valueType.schemaDocument shouldBe true
        val schemaData = types.getValue("kdr.core.SchemaDefEntry").properties.getValue(GE.data).valueType
        schemaData.properties.getValue(CCT.schema).valueType.schemaDocument shouldBe true
    }

    // A trait declaration is stored, its generated entry/data types are not: the slot's data has the DSL
    // inputs, and no `TraitDefEntry`-produced entry type leaks into the stored shape (issue #625).
    "a trait-declaration slot stores the declaration inputs, bounding appliesTo to the data kinds" {
        val config = coreConfigTraits(cxt)
        val canonical = parseSchemaTypes(
            WfDefSchema.defs(cxt) + ReportDefSchema.defs(cxt) + ClientDefSchema.defs(cxt),
        )
        val traitData = parseSchemaTypes(config.defs, existingTypes = canonical)
            .getValue("kdr.core.TraitDefEntry").properties.getValue(GE.data).valueType
        traitData.properties.keys.toList() shouldContainExactly
            listOf(
                CCT.traitId, CCT.typeName, CCT.appliesTo, CCT.description, CCT.dataSchema, CCT.writeWhen, CCT.writeMessage, CCT.readWhen,
                CCT.overrides,
            )
        // `appliesTo` is an array bounded to the data-kind names -- a stored trait cannot apply to a kind that
        // is not one.
        traitData.properties.getValue(CCT.appliesTo).valueType.itemType.shouldNotBeNull()
            .options.shouldNotBeNull().map { it.value } shouldContainExactly GedraDataType.entries.map { it.name }
    }

    // The enum-bounded fields on the other slots hold their closed sets (issue #625): a stored config cannot
    // carry an unrecognized usage kind, and the cfact slot keeps its declaration shape.
    "the enum-bounded slot fields carry their closed sets, and cfactDef keeps its declaration shape" {
        val types = parseSchemaTypes(
            coreConfigTraits(cxt).defs,
            existingTypes = parseSchemaTypes(
                WfDefSchema.defs(cxt) + ReportDefSchema.defs(cxt) + ClientDefSchema.defs(cxt),
            ),
        )
        fun slotData(entryType: String) = types.getValue("kdr.core.$entryType").properties.getValue(GE.data).valueType

        slotData("UsageDefEntry").properties.getValue(CCT.kind).valueType
            .options.shouldNotBeNull().map { it.value } shouldContainExactly UsageKind.entries.map { it.name }
        // Declaration only: name/group/description/toFrontend, and nothing that could author a production -- save the
        // user label that gives it (issue #2076), a rule the platform computes, naming a label and nothing more.
        slotData("CFactDefEntry").properties.keys.toList() shouldContainExactly
            listOf(CCT.name, CCT.group, CCT.description, CCT.toFrontend, CCT.userLabel, CCT.scope, CCT.overrides)
    }
})
