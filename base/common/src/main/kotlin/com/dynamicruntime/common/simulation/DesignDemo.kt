package com.dynamicruntime.common.simulation

import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.context.LiteCxt
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.gedra.traitDataTypeName
import com.dynamicruntime.common.gedra.workflow.WFC
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfSaveKind
import com.dynamicruntime.common.gedra.workflow.userHasLabel
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SLM
import com.dynamicruntime.common.schema.SchLayoutBuilder
import com.dynamicruntime.common.schema.SchLayoutMode
import com.dynamicruntime.common.schema.layout
import com.dynamicruntime.common.gedra.ClientJoinRole
import com.dynamicruntime.common.user.PERSONA

/*
 * The `simulation` package holds what a test sets up that is worth setting up the same way outside one: clients and
 * data a scenario provisions for a demo or for UAT, kept in main source so the tests, the `kdr-probe` scenarios and
 * (to come) a provisioning endpoint all build from one definition rather than from copies that drift. Nothing here
 * runs on its own; whatever provisions it is a test-instance affordance.
 */

/**
 * The Design View demo client (issue #972): a small client defined **in data** -- written to a running node as
 * stored configuration, the way a customer's client is -- so that its forms are definitions Design View can show
 * as the client's own, rather than ones compiled into a component.
 *
 * Its one form carries each case the inspector has to tell apart: copy written inline in a layout (label, description,
 * a bounds hint), a closed choice list, a field only an administrator sees and one only a requester sees
 * (`g-visibleWhen` -- the second is a ghost to the administrator using Design View), a field asked only under one
 * answer (a conditional), a field whose fields come from a shared named type (`schemaDef`), a field with no layout
 * entry -- whose form copy is the field's own -- and one its type's layout leaves out of a list that decides the order
 * (issue #1039), and -- beside it in the task -- the global `kdr:name` trait, which no client edits in place. The core
 * details workflow's form requires the headcount the request leaves optional, a form requirement (issue #1022). Its
 * workflows, a creation, a core details workflow, and a normal one, collect the same trait, which is what makes a
 * workflow's own copy (issue #984) visible as its own. The normal one, the logistics (issue #1071), shows only the
 * fields it arranges, so it and the core details workflow each save their own part of one request; its last step is a
 * reviewer's approval, which a client administrator without the `reviewer` label -- the designer -- sees as someone
 * else's.
 *
 * The `design-demo` probe scenario provisions it on a running node, and the Design View tests provision it in
 * theirs. A test asserts the demo's copy through the constants here (`titleLabel`, ...), not as literals, so the
 * demo's wording can be reworked for how it looks without breaking them.
 *
 * What it does not carry is copy pulled from a fragment file of its own, because a client cannot yet declare one.
 * Its stored configuration only *overlays* fragment files: a key it adds to a shipped file is an orphan, which the
 * trial refuses, and an overlay of a file no component ships -- though its keys do resolve at render -- is reported
 * by the fragment check as a declared-but-absent file, with its own content never checked. The sample's `acme`,
 * declared in source, shows copy pulled from a shipped fragment file.
 */
@Suppress("ConstPropertyName")
object DesignDemo {
    const val client = "designdemo"

    /** The simulation that provisions it (issue #997): `/fixture/simulate/design-demo`. */
    const val simulationName = "design-demo"

    /**
     * The instance-config key that provisions the demo as the node starts (issue #1248), set by the `reference`
     * flavor so a visitor there finds it to join; see `DesignDemoBootService`.
     */
    const val provisionAtBootKey = "designDemoProvisionAtBoot"
    const val configName = "designDemo"

    const val eventRequest = "eventRequest"
    const val contactType = "Contact"

    const val requestWorkflow = "requestEvent"
    const val reviewWorkflow = "reviewEvent"
    const val describeTask = "describe"
    const val detailsTask = "details"
    const val submitSave = "submit"

    // The logistics workflow (issue #1071): a second form over the same request, and a reviewer's approval.
    const val logisticsWorkflow = "planLogistics"
    const val arrangeTask = "arrange"
    const val arrangeSave = "saveLogistics"
    const val approveTask = "approvePlan"
    const val planApproved = "planApproved"
    const val reviewerLabel = "reviewer"

    /** The fields the logistics form shows: the ones it arranges, and those the data requires (the title, the rain plan). */
    val logisticsFields: List<String> = listOf(title, venue, backupPlan, catering)

    // The event request's fields.
    const val title = "title"
    const val attendees = "attendees"
    const val venue = "venue"
    const val budgetNote = "budgetNote"
    const val contact = "contact"
    const val backupPlan = "backupPlan"
    const val requesterNote = "requesterNote"
    const val contactName = "name"
    const val contactEmail = "email"
    const val contactPhone = "phone"
    const val catering = "catering"

    // Copy a test asserts, so the demo's wording can change under it.
    const val titleLabel = "What is the event?"
    const val contactEmailLabel = "Contact email"
}

/**
 * The demo client's configuration, built with the same DSL a component uses and written as a stored bundle by
 * whatever provisions it. [cxt] is only what the builder needs, so a [LiteCxt] serves. [client] is the client id it is
 * built for -- [DesignDemo.client], or that plus a suffix for a fresh copy of the same shape (issue #997); its types
 * take the client's namespace, so copies never share a name.
 */
fun designDemoConfig(cxt: KdrCxtBase = LiteCxt(), client: String = DesignDemo.client): GedraConfig =
    gedraConfig(cxt, DesignDemo.configName, clientNamespace(client), client) {
        defineClient(
            ClientDef(
                clientId = client,
                name = "Design demo",
                // Shown to visitors on a reference deployment's demo card and Join page (issue #1686).
                description = "An event request form to take apart in Design View: see what each part of a form is made of, " +
                    "and change it.",
                usageType = ClientUsageType.demo,
                audience = ClientAudience.internal,
                enabledEnvironments = setOf(ENV.unit, ENV.local, ENV.dev),
                // A global trait is supported only where a client includes it; its own traits need no mention.
                includedTraits = listOf(GT.name),
                // Whoever carries it approves a logistics plan (issue #1071).
                userLabels = listOf(DesignDemo.reviewerLabel),
                userLabelNotes = mapOf(DesignDemo.reviewerLabel to "Give this to whoever signs off event plans."),
                // A visitor to a reference deployment may join as its designer (issue #1248), to open Design View on
                // the demo's form and see what each part of it is made of.
                joinRoles = listOf(
                    ClientJoinRole(
                        name = PERSONA.admin,
                        label = "Designer",
                        persona = PERSONA.admin,
                        summary = "Administer the demo: open its event request in Design View, and run its workflows.",
                    ),
                ),
            ),
        )
        cfact(DesignDemo.planApproved, "designDemo", "True, in the logistics workflow, once a reviewer has approved the plan.",
            scope = CScope.engagement)

        // Its home page's own words (issue #1692): what the demo is and how to start taking its form apart, in place of
        // the deployment's, which say what the site is.
        fragmentOverlay(HFRAG.home) {
            namespace(HFRAG.homeNs) {
                key(HFRAG.title, "Design demo")
                key(
                    HFRAG.intro,
                    "The **Design demo** is an event request form, built to be taken apart in Design View. Each part of the " +
                        "form, from a field's label and hint to a field only administrators see, comes from configuration " +
                        "that you can look at and change.\n\n" +
                        "Open **Forms** from the menu, and choose **Create a form** to start an event request. Then choose " +
                        "**Design** at the end of the form's header: each part of the form is outlined, and choosing one " +
                        "shows the definition behind it.",
                )
            }
        }

        // A shared type: declared once, referenced from the request -- so its fields belong to a `schemaDef` entry
        // rather than to the trait that uses it.
        type(DesignDemo.contactType) {
            type = SCT.kObject
            description = "Who to talk to about the event."
            property(DesignDemo.contactName, "The contact's name.")
            property(DesignDemo.contactEmail, "The contact's email address.")
            property(DesignDemo.contactPhone, "A number to reach the contact on the day.") { title = "Phone number" }
            // A list that decides the order: the phone, which it leaves out, follows the fields it names -- and the
            // shared editor cannot give the phone copy, since that would add it to the list.
            layout(mode = SchLayoutMode.reorder) {
                field(DesignDemo.contactName, label = "Contact name")
                field(DesignDemo.contactEmail, label = DesignDemo.contactEmailLabel, hint = "We only use this about the event.")
            }
        }

        trait("EventRequestEntry", DesignDemo.eventRequest, setOf(GedraDataType.formDoc), "A request to hold an event.") {
            property(DesignDemo.title, "What the event is.", required = true)
            property(DesignDemo.attendees, "How many people are expected.") {
                type = SCT.integer
                minimum = 1
                maximum = 200
            }
            property(DesignDemo.venue, "Where the event is held.") {
                option("office", "At the office")
                option("hotel", "A hotel")
                option("outdoors", "Outdoors")
            }
            property(DesignDemo.budgetNote, "A note on budget, for administrators.") {
                longText = true
                visibleWhen = CFACTS.hasAdminLevel
            }
            property(DesignDemo.contact, "Who to talk to.") { ref(DesignDemo.contactType) }
            property(DesignDemo.backupPlan, "What happens if the weather turns.") { longText = true }
            // No layout entry: the form shows a label made from the name, and this description.
            property(DesignDemo.catering, "Whether the event needs food and drink.") { type = SCT.boolean }
            property(DesignDemo.requesterNote, "Anything the requester wants the organizers to know.") {
                longText = true
                visibleWhen = "~${CFACTS.hasAdminLevel}"
            }
            // Asked only for an outdoor event -- so Design View shows it as a ghost until that venue is chosen.
            presentWhen(DesignDemo.backupPlan, on = DesignDemo.venue, value = "outdoors")
            layout(label = "Event request") {
                field(DesignDemo.title, label = DesignDemo.titleLabel, description = "A short name people will recognize.")
                field(DesignDemo.attendees, label = "Expected attendees", hint = $$"Between ${min} and ${max} people.")
                field(DesignDemo.venue, label = "Venue")
                field(DesignDemo.budgetNote, label = "Budget note", description = "Only administrators see this field.")
                field(DesignDemo.backupPlan, label = "Rain plan")
                field(DesignDemo.requesterNote, label = "Anything else?", description = "Requesters see this; administrators do not.")
            }
        }

        workflow(DesignDemo.requestWorkflow, WfEntry.creation) {
            label = "Request an event"
            task(DesignDemo.describeTask, "Describe the event") {
                trait(DesignDemo.eventRequest)
                trait(GT.name)
                save(DesignDemo.submitSave, "Submit the request")
            }
        }

        workflow(DesignDemo.reviewWorkflow, WfEntry.coreDetails) {
            label = "Event request"
            // The review's own form asks for the headcount, which the request leaves optional (issue #1022): a form
            // requirement, not a schema change -- a request saved without it reads here as unfinished. The entry
            // restates the shared copy, since a workflow's entry for a field replaces the shared one whole.
            alterType(
                "${clientNamespace(client)}.${traitDataTypeName("EventRequestEntry")}",
                mapOf(
                    SCH.layout to SchLayoutBuilder(null).apply {
                        field(DesignDemo.attendees, label = "Expected attendees", hint = $$"Between ${min} and ${max} people.", required = true)
                    }.build(),
                ),
            )
            task(DesignDemo.detailsTask, "Event details") {
                trait(DesignDemo.eventRequest)
                trait(GT.name)
                save("saveDetails", "Save the details", WfSaveKind.edit)
            }
        }

        // A second form over the same request (issue #1071), as a normal workflow -- a form is engaged in it. Its form
        // shows only the fields it arranges (and those the data requires), so its save writes those and leaves the rest
        // of the request -- what the core details workflow above collects -- as it is. Then a reviewer approves: a step the designer
        // does not carry the label for, so it is someone else's.
        workflow(DesignDemo.logisticsWorkflow, WfEntry.normal) {
            label = "Plan the logistics"
            alterType(
                "${clientNamespace(client)}.${traitDataTypeName("EventRequestEntry")}",
                mapOf(
                    SCH.layout to mapOf(
                        SL.label to "Logistics",
                        SL.mode to SLM.authoritative,
                        SL.schemaFields to DesignDemo.logisticsFields.map { mapOf(SL.field to it) },
                    ),
                ),
            )
            task(DesignDemo.arrangeTask, "Arrange the venue and catering") {
                trait(DesignDemo.eventRequest)
                save(DesignDemo.arrangeSave, "Save the logistics", WfSaveKind.edit)
            }
            task(DesignDemo.approveTask, "Approve the plan") {
                approval(DesignDemo.planApproved, "Check the venue and catering, then approve the plan.", "Approve the plan")
                // A reviewer is whoever carries the client's `reviewer` label: the `kdr:reviewer` fact on this task.
                function(userHasLabel { label = DesignDemo.reviewerLabel })
                // Tried in order: approved; not yet its turn; a reviewer's to approve; anyone else waits.
                display {
                    whenCfacts(DesignDemo.planApproved) { text($$"The plan has been approved by ${approvedByName}.") }
                    whenCfacts("~${WFC.isCta}") {
                        text("The logistics must be saved before the plan is reviewed.")
                        disabled = true
                    }
                    whenCfacts(WFC.reviewer) { defaultRendering() }
                    otherwise { text("A reviewer approves the plan.") }
                }
            }
            formFact(WSC.finished, DesignDemo.planApproved)
        }
    }
