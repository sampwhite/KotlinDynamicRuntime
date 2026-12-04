package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.DesignRefusal
import com.dynamicruntime.common.gedra.DesignView
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraConfigType
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraId
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WfDeclared
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WorkflowService
import com.dynamicruntime.common.http.request.ROLE
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.simulation.DesignDemo
import com.dynamicruntime.common.simulation.provisionDesignDemo
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain

/**
 * Editing a form's copy as a workflow variant from Design View (issue #984): the edit endpoint, the workflow's own
 * wording delivered on its pages only, the Design View block's account of it, reset, the stale-edit refusal, the
 * stale marker, and the load checks on a workflow's type alterations. Over the demo client, whose two workflows
 * collect the same trait -- which is what makes "this workflow only" visible.
 */
class DesignEditTest : StringSpec({
    val cxt = TestInstances.default("designEdit984")
    // Provisioned by its simulation (issue #997), so its configuration is published -- a Design View save publishes,
    // as the Clients page's editors do, and refuses a config carrying unpublished changes (issue #1026). A copy of its
    // own (the suffix): this spec edits the client, and the shared instance's plain `designdemo` belongs to
    // `DemoSimulationsTest`, which provisions it again to prove a rerun is safe.
    val client = provisionDesignDemo(cxt, "edit984").clients.single()
    val admin = TestUser.create(cxt, "designer@$client.test", level = ROLE.admin, userClient = client)
    val design = mapOf(EP.view to DSV.design)
    val viewPath = clientPath(GEP.workflowView, client)

    // A form, so the core details workflow -- the second over the same trait -- has a view to compare against.
    val formId = admin.postData(
        clientPath(GEP.workflowSave, client),
        mapOf(
            WFD.workflowId to DesignDemo.requestWorkflow, GDF.taskId to DesignDemo.describeTask, GDF.saveId to DesignDemo.submitSave,
            GDF.entries to listOf(
                mapOf("traitId" to DesignDemo.eventRequest, "data" to mapOf(DesignDemo.title to "Offsite")),
                mapOf("traitId" to "kdr:name", "data" to mapOf("name" to "Offsite 2027")),
            ),
        ),
    )[WSF.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr()!!

    fun requestView(): Map<String, Any?> = admin.getData(viewPath, design)
    fun reviewView(): Map<String, Any?> = admin.getData(viewPath, design + mapOf(GDF.gedraId to formId))
    fun block(view: Map<String, Any?>) = view[DSV.designBlock].toJsonMapOrEmpty()
    fun typeNamed(view: Map<String, Any?>, key: String, slot: String = CCT.traitDef): String =
        block(view)[DSV.types].toJsonMapOrEmpty().entries.first {
            val a = it.value.toJsonMapOrEmpty()
            a[DSV.key] == key && a[DSV.slot] == slot
        }.key
    fun label(view: Map<String, Any?>, type: String, field: String): String? =
        view["fieldLayouts"].toJsonMapOrEmpty()[type].toJsonMapOrEmpty()[SL.schemaFields].toJsonListOfMaps()
            .firstOrNull { it[SL.field] == field }?.get(SL.label).toOptStr()
    fun editArgs(type: String, field: String, entry: Map<String, Any?>?, basedOn: String = block(requestView())[DSV.basedOn].toOptStr()!!) =
        buildMap {
            put(DSV.workflowId, DesignDemo.requestWorkflow)
            put(DSV.typeName, type)
            put(DSV.field, field)
            entry?.let { put(DSV.entry, it) }
            put(DSV.basedOn, basedOn)
        }
    fun edit(type: String, field: String, entry: Map<String, Any?>?) = admin.postData(DSV.layoutEntryEdit, editArgs(type, field, entry))

    val dataType = typeNamed(requestView(), DesignDemo.eventRequest)
    val contactType = "client.$client.${DesignDemo.contactType}"

    "the block says the workflow's copy can be edited here, with the stamp to edit against" {
        val b = block(requestView())
        b[DSV.canEdit] shouldBe true
        (b[DSV.basedOn] as String).isNotBlank() shouldBe true
    }

    "an edit shows on that workflow's pages only, and the block accounts for it" {
        edit(dataType, DesignDemo.title, mapOf(SL.label to "Name the event"))
        label(requestView(), dataType, DesignDemo.title) shouldBe "Name the event"
        // The core details workflow collects the same trait and keeps the shared copy.
        label(reviewView(), dataType, DesignDemo.title) shouldBe DesignDemo.titleLabel
        val facts = block(requestView())[DSV.layoutEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[DesignDemo.title]
            .toJsonMapOrEmpty()
        facts[DSV.entry].toJsonMapOrEmpty()[SL.label] shouldBe "Name the event"
        facts[DSV.inherited].toJsonMapOrEmpty()[SL.label] shouldBe DesignDemo.titleLabel
        facts[DSV.inheritedChanged] shouldBe false
    }

    "a field of a referenced type is altered the same way, by naming that type" {
        edit(contactType, DesignDemo.contactEmail, mapOf(SL.label to "Email for the organizers"))
        label(requestView(), contactType, DesignDemo.contactEmail) shouldBe "Email for the organizers"
        label(reviewView(), contactType, DesignDemo.contactEmail) shouldBe DesignDemo.contactEmailLabel
    }

    "an edit based on a definition that has since changed is refused" {
        val stale = block(requestView())[DSV.basedOn].toOptStr()!!
        edit(dataType, DesignDemo.venue, mapOf(SL.label to "Where"))
        admin.expectError(409, DSV.layoutEntryEdit, editArgs(dataType, DesignDemo.venue, mapOf(SL.label to "Somewhere"), stale))
        label(requestView(), dataType, DesignDemo.venue) shouldBe "Where"
    }

    "an entry the layout checks refuse is not stored" {
        admin.expectError(400, DSV.layoutEntryEdit, editArgs(dataType, "noSuchField", mapOf(SL.label to "Nothing")))
    }

    "a malformed template, or a fragment pull written for the frontend, is refused and not stored" {
        val refusals = mapOf(
            $$"Name ${unclosed" to "is a malformed template",
            $$"${@t(\"design.title\")}" to "uses a frontend fragment pull",
        )
        for ((bad, why) in refusals) {
            admin.expectError(400, DSV.layoutEntryEdit, editArgs(dataType, DesignDemo.title, mapOf(SL.label to bad)))
                .toString() shouldContain why
        }
        label(requestView(), dataType, DesignDemo.title) shouldBe "Name the event"
    }

    "the block says when the shared copy has changed since the workflow overrode it" {
        // The client's own wording for the title changes after the workflow made its own.
        val configId = GedraId.of(GedraConfigType.configDoc, client, DesignDemo.configName)
        GedraConfigService.get(cxt).patchConfigs(cxt.mkSubContext("setup", client)) { edit(configId) { slots ->
            slots + (
                CCT.traitDef to slots[CCT.traitDef].orEmpty().map { t ->
                    if (t[CCT.traitId] != DesignDemo.eventRequest) return@map t
                    val data = t[CCT.dataSchema].toJsonMapOrEmpty()
                    val layout = data[SCH.layout].toJsonMapOrEmpty()
                    val fields = layout[SL.schemaFields].toJsonListOfMaps().map {
                        if (it[SL.field] == DesignDemo.title) it + (SL.label to "What are we holding?") else it
                    }
                    t + (CCT.dataSchema to (data + (SCH.layout to (layout + (SL.schemaFields to fields)))))
                }
                )
        } }.single()
        // Published, as an edit on the Clients page would be: Design View saves refuse a config left with a draft.
        GedraConfigService.get(cxt).publish(cxt.mkSubContext("setup", client), listOf(configId))
        GedraConfigReload.reloadClient(cxt, client)
        val facts = block(requestView())[DSV.layoutEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[DesignDemo.title]
            .toJsonMapOrEmpty()
        facts[DSV.inheritedChanged] shouldBe true
        // The workflow's own wording still stands; the core details workflow picks up the client's new one.
        label(requestView(), dataType, DesignDemo.title) shouldBe "Name the event"
        label(reviewView(), dataType, DesignDemo.title) shouldBe "What are we holding?"
    }

    "reset goes back to the inherited copy and leaves no alteration behind" {
        for ((type, field) in listOf(dataType to DesignDemo.title, dataType to DesignDemo.venue, contactType to DesignDemo.contactEmail)) {
            edit(type, field, null)
        }
        label(requestView(), dataType, DesignDemo.title) shouldBe "What are we holding?"
        block(requestView()).containsKey(DSV.layoutEdits) shouldBe false
        val def = admin.getItem(DSV.definition, mapOf(DSV.slot to CCT.workflowDef, DSV.key to DesignDemo.requestWorkflow))[DSV.entry]
            .toJsonMapOrEmpty()[CCT.definition].toJsonMapOrEmpty()
        def.containsKey(WFD.types) shouldBe false
        def.containsKey(WFD.typeBasis) shouldBe false
    }

    // --- page-level copy (issue #1070) ---

    fun basedOn(): String = block(requestView())[DSV.basedOn].toOptStr()!!
    fun labelArgs(label: String?, taskId: String? = null, saveId: String? = null, stamp: String = basedOn()) = buildMap {
        put(DSV.workflowId, DesignDemo.requestWorkflow)
        taskId?.let { put(DSV.taskId, it) }
        saveId?.let { put(DSV.saveId, it) }
        label?.let { put(DSV.label, it) }
        put(DSV.basedOn, stamp)
    }
    fun describeTask(view: Map<String, Any?>) = view[WFD.tasks].toJsonListOfMaps().single { it[WFD.id] == DesignDemo.describeTask }
    fun heading(view: Map<String, Any?>): String? = view["fieldLayouts"].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[SL.label].toOptStr()

    "the workflow's own labels -- the page title, a task's, a save's -- are edited in its definition" {
        admin.postData(DSV.labelEdit, labelArgs("Plan an event"))
        requestView()[WFD.label] shouldBe "Plan an event"
        admin.postData(DSV.labelEdit, labelArgs("Tell us about it", taskId = DesignDemo.describeTask))
        describeTask(requestView())[WFD.label] shouldBe "Tell us about it"
        admin.postData(DSV.labelEdit, labelArgs("Send the request", taskId = DesignDemo.describeTask, saveId = DesignDemo.submitSave))
        describeTask(requestView())[WFD.saves].toJsonListOfMaps().single()[WFD.label] shouldBe "Send the request"
        // The workflow's own label is optional: cleared, the page falls back to its generic title.
        admin.postData(DSV.labelEdit, labelArgs(null))
        requestView()[WFD.label].toOptStr().orEmpty() shouldBe ""
    }

    "a task's or a save's label cannot be cleared, a task or save the workflow lacks is refused, and so is a stale edit" {
        admin.expectError(400, DSV.labelEdit, labelArgs(" ", taskId = DesignDemo.describeTask)).toString() shouldContain "needs a label"
        admin.expectError(400, DSV.labelEdit, labelArgs("Nope", taskId = "noSuchTask")).toString() shouldContain "no task"
        admin.expectError(400, DSV.labelEdit, labelArgs("Nope", taskId = DesignDemo.describeTask, saveId = "noSuchSave"))
        val stale = basedOn()
        admin.postData(DSV.labelEdit, labelArgs("Plan it"))
        admin.expectError(409, DSV.labelEdit, labelArgs("Plan it again", stamp = stale))
        requestView()[WFD.label] shouldBe "Plan it"
        // A label is a backend template, checked as one at the save: a pull must resolve.
        admin.expectError(400, DSV.labelEdit, labelArgs("""%{@t("noSuchFile1070.ns.key")}""")).toString() shouldContain "noSuchFile1070"
    }

    "a workflow's own heading shows on its pages only, and says when the shared heading has changed since" {
        val shared = heading(reviewView())
        admin.postData(DSV.headingEdit, mapOf(DSV.workflowId to DesignDemo.requestWorkflow, DSV.typeName to dataType, DSV.label to "About the event", DSV.basedOn to basedOn()))
        heading(requestView()) shouldBe "About the event"
        heading(reviewView()) shouldBe shared
        val facts = block(requestView())[DSV.headingEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()
        facts[DSV.label] shouldBe "About the event"
        facts[DSV.inherited] shouldBe shared
        facts[DSV.inheritedChanged] shouldBe false

        // The shared heading changes, for every workflow: the core details workflow shows it, and the block says the
        // override is behind.
        val sharedBasedOn = admin.getItem(DSV.definition, mapOf(DSV.slot to CCT.traitDef, DSV.key to DesignDemo.eventRequest))[DSV.sharedBasedOn]
        admin.postData(DSV.sharedHeadingEdit, mapOf(DSV.typeName to dataType, DSV.label to "The event", DSV.sharedBasedOn to sharedBasedOn))
        heading(reviewView()) shouldBe "The event"
        heading(requestView()) shouldBe "About the event"
        block(requestView())[DSV.headingEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[DSV.inheritedChanged] shouldBe true

        // Reset: the shared heading again, and no alteration left behind.
        admin.postData(DSV.headingEdit, mapOf(DSV.workflowId to DesignDemo.requestWorkflow, DSV.typeName to dataType, DSV.basedOn to basedOn()))
        heading(requestView()) shouldBe "The event"
        block(requestView()).containsKey(DSV.headingEdits) shouldBe false
        val def = admin.getItem(DSV.definition, mapOf(DSV.slot to CCT.workflowDef, DSV.key to DesignDemo.requestWorkflow))[DSV.entry]
            .toJsonMapOrEmpty()[CCT.definition].toJsonMapOrEmpty()
        def.containsKey(WFD.types) shouldBe false
        def.containsKey(WFD.typeBasis) shouldBe false

        // Removed from the shared definition, there is no heading: the page falls back to the type's own title. The
        // layout keeps its field copy.
        fun sharedLayout() = admin.getItem(DSV.definition, mapOf(DSV.slot to CCT.traitDef, DSV.key to DesignDemo.eventRequest))
        admin.postData(DSV.sharedHeadingEdit, mapOf(DSV.typeName to dataType, DSV.sharedBasedOn to sharedLayout()[DSV.sharedBasedOn]))
        heading(reviewView()) shouldBe null
        sharedLayout()[DSV.entry].toJsonMapOrEmpty()[CCT.dataSchema].toJsonMapOrEmpty()[SCH.layout].toJsonMapOrEmpty()
            .containsKey(SL.schemaFields) shouldBe true
        // And given back, as the demo had it.
        admin.postData(DSV.sharedHeadingEdit, mapOf(DSV.typeName to dataType, DSV.label to shared, DSV.sharedBasedOn to sharedLayout()[DSV.sharedBasedOn]))
        heading(reviewView()) shouldBe shared
    }

    fun intro(view: Map<String, Any?>): String? =
        view["fieldLayouts"].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[SL.description].toOptStr()

    "an introduction is edited beside the heading, at both levels, and the override says when the shared one changed" {
        fun sharedLayout() = admin.getItem(DSV.definition, mapOf(DSV.slot to CCT.traitDef, DSV.key to DesignDemo.eventRequest))
        val shared = heading(reviewView())
        fun sharedEdit(intro: String?) = admin.postData(
            DSV.sharedHeadingEdit,
            listOfNotNull(
                DSV.typeName to dataType, DSV.label to shared, intro?.let { DSV.description to it },
                DSV.sharedBasedOn to sharedLayout()[DSV.sharedBasedOn],
            ).toMap(),
        )
        fun ownEdit(intro: String?) = admin.postData(
            DSV.headingEdit,
            listOfNotNull(
                DSV.workflowId to DesignDemo.requestWorkflow, DSV.typeName to dataType, intro?.let { DSV.description to it },
                DSV.basedOn to basedOn(),
            ).toMap(),
        )
        // Shared, for every workflow: the heading kept, an introduction added beside it.
        sharedEdit("What it is.")
        intro(reviewView()) shouldBe "What it is."
        intro(requestView()) shouldBe "What it is."

        // The workflow's own introduction, with the shared heading kept: its pages only.
        ownEdit("Tell us about it.")
        intro(requestView()) shouldBe "Tell us about it."
        heading(requestView()) shouldBe shared
        intro(reviewView()) shouldBe "What it is."
        val facts = block(requestView())[DSV.headingEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()
        facts.containsKey(DSV.label) shouldBe false
        facts[DSV.description] shouldBe "Tell us about it."
        facts[DSV.inheritedDescription] shouldBe "What it is."
        facts[DSV.inheritedChanged] shouldBe false

        // The shared introduction changes: the override is behind.
        sharedEdit("What it is, and why.")
        val behind = block(requestView())[DSV.headingEdits].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()
        behind[DSV.inheritedChanged] shouldBe true

        // Reset, and the shared introduction removed: as the demo had it.
        ownEdit(null)
        intro(requestView()) shouldBe "What it is, and why."
        block(requestView()).containsKey(DSV.headingEdits) shouldBe false
        sharedEdit(null)
        intro(reviewView()) shouldBe null
        heading(reviewView()) shouldBe shared
    }

    "a workflow may alter only a type its pages draw -- refused at the reload, outside production" {
        val other = "alterBad984"
        val config = gedraConfig(cxt, "${other}cfg", clientNamespace(other), other) {
            defineClient(
                ClientDef(
                    clientId = other, name = other, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            type("Unshown") { property("x", "A value.") }
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The text.") }
            workflow("make", WfEntry.creation) {
                task("ask", "Ask") {
                    trait("note")
                    save("create", "Create")
                }
                alterType(
                    "client.$other.Unshown",
                    mapOf(SCH.layout to mapOf(SL.schemaFields to listOf(mapOf(SL.field to "x", SL.label to "Ex")))),
                )
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", other), config)
        shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, other) }.fullMessage() shouldContain
            "which its pages do not show"
    }

    "a workflow altering a type that is not there is told so, with the types its pages show (#1939)" {
        val other = "alterMissing1939"
        val config = gedraConfig(cxt, "${other}cfg", clientNamespace(other), other) {
            defineClient(
                ClientDef(
                    clientId = other, name = other, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The text.") }
            workflow("make", WfEntry.creation) {
                task("ask", "Ask") {
                    trait("note")
                    save("create", "Create")
                }
                // The short name of the type its page shows, as the assistant once wrote it.
                alterType("NoteData", mapOf(SCH.layout to mapOf(SL.label to "Your note")))
            }
        }
        GedraConfigService.get(cxt).writeConfig(cxt.mkSubContext("setup", other), config)
        shouldThrow<KdrException> { GedraConfigReload.reloadClient(cxt, other) }.fullMessage() shouldContain
            "alters the type 'NoteData', but no type has that name. Its pages show 'client.$other.NoteData'."
    }

    "a workflow alteration of anything but a layout is refused at the write" {
        val configId = GedraId.of(GedraConfigType.configDoc, client, DesignDemo.configName)
        shouldThrow<KdrException> {
            GedraConfigService.get(cxt).patchConfigs(cxt.mkSubContext("setup", client), trial = true) { edit(configId) { slots ->
                slots + (
                    CCT.workflowDef to slots[CCT.workflowDef].orEmpty().map { w ->
                        if (w[CCT.workflowId] != DesignDemo.requestWorkflow) return@map w
                        val def = w[CCT.definition].toJsonMapOrEmpty()
                        w + (CCT.definition to (def + (WFD.types to mapOf(dataType to mapOf(SCH.properties to emptyMap<String, Any?>())))))
                    }
                    )
            } }.single()
        }.fullMessage() shouldContain "may alter only a type's 'g-layout'"
    }

    "a workflow declared in another client's code, or a global one, cannot be edited here; one in the client's own can" {
        fun declaredIn(owner: String, namespace: String): WfDeclared {
            val bundle = gedraConfig(LiteCxt(), "inCode984", namespace, owner) {
                workflow("inCode", WfEntry.creation) {
                    task("ask", "Ask") {
                        trait(DesignDemo.eventRequest)
                        save("make", "Make")
                    }
                }
            }
            return WfDeclared(bundle, bundle.workflows.getValue("inCode"))
        }
        val clientCxt = cxt.mkSubContext("setup", client)
        for (declared in listOf(declaredIn("otherClient984", clientNamespace("otherClient984")), declaredIn("global", "kdr.inCode984"))) {
            val refusal = DesignView.editRefusal(clientCxt, declared)
            refusal?.code shouldBe DesignRefusal.declaredInSource
            refusal?.message.orEmpty() shouldContain "shared wording"
        }
        // The client's own code is edited by storing an overlay of it (issue #1670), so it is not refused for that.
        DesignView.editRefusal(clientCxt, declaredIn(client, clientNamespace(client)))?.code shouldNotBe DesignRefusal.declaredInSource
    }

    "a client with a sandbox is sent to it to edit" {
        val parent = "sandboxed984"
        val config = gedraConfig(cxt, "main", clientNamespace(parent), parent) {
            defineClient(
                ClientDef(
                    clientId = parent, name = parent, usageType = ClientUsageType.dev,
                    audience = ClientAudience.internal, enabledEnvironments = setOf(ENV.unit, ENV.local), sandbox = true,
                ),
            )
            trait("NoteEntry", "note", setOf(GedraDataType.formDoc), "A note.") { property("text", "The text.") }
            workflow("make", WfEntry.creation) {
                task("ask", "Ask") {
                    trait("note")
                    save("create", "Create")
                }
            }
        }
        val parentCxt = cxt.mkSubContext("setup", parent)
        GedraConfigService.get(cxt).writeConfig(parentCxt, config)
        // The published definition is what decides that a client has a sandbox.
        GedraConfigService.get(cxt).publish(parentCxt, listOf(GedraId.of(GedraConfigType.configDoc, parent, "main")))
        GedraConfigReload.reloadClient(cxt, parent)
        val declared = WorkflowService.get(cxt).forClient(parent).workflow("make")!!
        val refusal = DesignView.editRefusal(parentCxt, declared)
        refusal?.code shouldBe DesignRefusal.publishedOnly
        refusal?.message.orEmpty() shouldContain "previews changes in its sandbox"
    }

    "a client set to run its published configuration, with no sandbox, still edits here: the save publishes" {
        GedraConfigService.get(cxt).setPublishedOnly(cxt.mkSubContext("setup", client), client, true)
        try {
            block(requestView())[DSV.canEdit] shouldBe true
            edit(dataType, DesignDemo.title, mapOf(SL.label to "Published at once"))
            // Live on the page, because the save published it -- as a Clients page edit of this client would.
            label(requestView(), dataType, DesignDemo.title) shouldBe "Published at once"
            edit(dataType, DesignDemo.title, null)
        } finally {
            GedraConfigService.get(cxt).setPublishedOnly(cxt.mkSubContext("setup", client), client, false)
        }
    }

    "a configuration carrying somebody's unpublished changes is refused, and the block says why" {
        // An unpublished change, made beside Design View: a save here would publish it too (issue #1026).
        val configId = GedraId.of(GedraConfigType.configDoc, client, DesignDemo.configName)
        GedraConfigService.get(cxt).patchConfigs(cxt.mkSubContext("setup", client)) { edit(configId) { it } }.single()
        try {
            block(requestView())[DSV.canEdit] shouldBe false
            block(requestView())[DSV.editRefusalCode] shouldBe DesignRefusal.unpublishedChanges.name
            admin.expectError(400, DSV.layoutEntryEdit, editArgs(dataType, DesignDemo.title, mapOf(SL.label to "Nope")))
                .toString() shouldContain "has unpublished changes"
        } finally {
            GedraConfigService.get(cxt).publish(cxt.mkSubContext("setup", client), listOf(configId))
        }
        block(requestView())[DSV.canEdit] shouldBe true
        block(requestView()).containsKey(DSV.editRefusalCode) shouldBe false
    }

    // The workflow copy editor's form requirements (issue #1048): saved into the workflow's own entry, beside its copy.
    "a form requirement saved from the editor holds on that workflow's save, and reset removes it" {
        val save = clientPath(GEP.workflowSave, client)
        fun request(vararg data: Pair<String, Any?>) = mapOf(
            WFD.workflowId to DesignDemo.requestWorkflow, GDF.taskId to DesignDemo.describeTask, GDF.saveId to DesignDemo.submitSave,
            GDF.entries to listOf(
                mapOf("traitId" to DesignDemo.eventRequest, "data" to mapOf(DesignDemo.title to "Picnic", *data)),
                mapOf("traitId" to GT.name, "data" to mapOf(GT.nameField to "Picnic")),
            ),
        )
        edit(dataType, DesignDemo.catering, mapOf(SL.required to true))
        edit(dataType, DesignDemo.venue, mapOf(SL.label to "Venue", SL.choices to listOf(mapOf(SL.value to "office"), mapOf(SL.value to "hotel", SL.label to "A conference hotel"))))
        val fields = requestView()["fieldLayouts"].toJsonMapOrEmpty()[dataType].toJsonMapOrEmpty()[SL.schemaFields].toJsonListOfMaps()
        fields.single { it[SL.field] == DesignDemo.catering }[SL.required] shouldBe true
        fields.single { it[SL.field] == DesignDemo.venue }[SL.choices].toJsonListOfMaps().map { it[SL.value] } shouldBe listOf("office", "hotel")

        admin.expectError(400, save, request(DesignDemo.venue to "office")).toString() shouldContain "catering"
        admin.expectError(400, save, request(DesignDemo.venue to "outdoors", DesignDemo.catering to true, DesignDemo.backupPlan to "Tents"))
            .toString() shouldContain "not offered on this form"
        admin.postData(save, request(DesignDemo.venue to "hotel", DesignDemo.catering to false))[WSF.saved] shouldBe true

        edit(dataType, DesignDemo.catering, null)
        edit(dataType, DesignDemo.venue, null)
        admin.postData(save, request(DesignDemo.venue to "outdoors", DesignDemo.backupPlan to "Tents"))[WSF.saved] shouldBe true
    }

    // An administrator of every client opening another client's form designs it in that client (the client is named,
    // since their own -- `hub` -- holds none of its definitions); a client's own administrator may not name another.
    "an administrator of every client designs another client's form by naming it, and nobody else may" {
        val everyClient = TestUser.createFullAdmin(cxt, "every@hub1048.test")
        val read = everyClient.getItem(DSV.definition, mapOf(DSV.slot to CCT.traitDef, DSV.key to DesignDemo.eventRequest, DSV.client to client))
        read[DSV.entry].toJsonMapOrEmpty()[CCT.traitId] shouldBe DesignDemo.eventRequest
        everyClient.postData(DSV.layoutEntryEdit, editArgs(dataType, DesignDemo.title, mapOf(SL.label to "Named from the hub")) + (DSV.client to client))
        label(requestView(), dataType, DesignDemo.title) shouldBe "Named from the hub"
        edit(dataType, DesignDemo.title, null)

        admin.expectError(403, DSV.definition, args = mapOf(DSV.slot to CCT.traitDef, DSV.key to DesignDemo.eventRequest, DSV.client to "hub"))
    }
})
