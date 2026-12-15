package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.COV
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.gedra.DesignOrigin
import com.dynamicruntime.common.gedra.IMP
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SLLA
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchLayoutField
import com.dynamicruntime.common.schema.SchLayoutMode
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfMaps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Design View's pure pieces (issue #972): the field plan both presentations follow, the walk from a field's data path
 * to the named type that declares it, the address said for people, and reading the backend's block. The rendering --
 * markers, ghosts, the inspector -- is checked in a browser.
 */
class DesignViewTest {
    private val types: Map<String, SchType> = parseSchemaTypes(
        mapOf(
            "client.demo.Contact" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf("email" to mapOf(SCH.type to SCT.string)),
            ),
            "client.demo.Request" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "title" to mapOf(SCH.type to SCT.string),
                    "venue" to mapOf(SCH.type to SCT.string),
                    "rainPlan" to mapOf(SCH.type to SCT.string),
                    "adminNote" to mapOf(SCH.type to SCT.string, SCH.visibleWhen to "kdr:hasAdminLevel"),
                    "total" to mapOf(SCH.type to SCT.number, SCH.derived to true),
                    "contact" to mapOf(SCH.dRef to $$"#/$defs/client.demo.Contact"),
                    "guests" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to $$"#/$defs/client.demo.Contact")),
                    "extra" to mapOf(
                        SCH.type to SCT.kObject,
                        SCH.properties to mapOf("note" to mapOf(SCH.type to SCT.string)),
                    ),
                ),
                // `rainPlan` is asked only for an outdoor venue.
                SCH.kIf to mapOf(
                    SCH.required to listOf("venue"),
                    SCH.properties to mapOf("venue" to mapOf(SCH.const to "outdoors")),
                ),
                SCH.kThen to mapOf(SCH.required to listOf("rainPlan")),
                SCH.kElse to mapOf(SCH.not to mapOf(SCH.required to listOf("rainPlan"))),
            ),
        ),
    )
    private val request = types.getValue("client.demo.Request")

    private fun opts(admin: Boolean, layout: SchLayout? = null) = FormOpts(
        friendly = true,
        gateAllows = { admin },
        fieldLayouts = layout?.let { mapOf("client.demo.Request" to it) } ?: emptyMap(),
    )

    private fun plan(values: Map<String, Any?>, editable: Boolean, o: FormOpts): List<PlannedField> {
        val condition = request.condition
        val forbidden = condition?.forbiddenWhen(condition.holds(request, values)) ?: emptySet()
        return formFieldPlan(request, values, "", editable, forbidden, o)
    }

    private fun hiddenOf(p: List<PlannedField>): Map<String, FieldHidden> =
        p.mapNotNull { f -> f.hidden?.let { f.name to it } }.toMap()

    @Test
    fun eachHiddenFieldSaysWhyAndTheRestAreDrawnInOrder() {
        val p = plan(emptyMap(), editable = true, opts(admin = false))
        assertEquals(listOf("title", "venue", "contact", "guests", "extra"), p.filter { it.hidden == null }.map { it.name })
        assertEquals(
            mapOf("rainPlan" to FieldHidden.forbidden, "adminNote" to FieldHidden.notForViewer, "total" to FieldHidden.derived),
            hiddenOf(p),
        )
    }

    /** One decision, two presentations: answering "outdoors" and being an administrator each bring a ghost back. */
    @Test
    fun theSameRuleDecidesBothPresentations() {
        val p = plan(mapOf("venue" to "outdoors"), editable = true, opts(admin = true))
        assertEquals(mapOf("total" to FieldHidden.derived), hiddenOf(p))
        // A read-only form shows a visibility-gated field whatever the viewer, as it always has.
        assertNull(hiddenOf(plan(emptyMap(), editable = false, opts(admin = false)))["adminNote"])
    }

    @Test
    fun anAuthoritativeLayoutLeavesTheRestOutAtTheEnd() {
        val layout = SchLayout(
            fragmentFileId = null, label = null,
            fields = listOf(SchLayoutField("venue", null, null, null), SchLayoutField("title", null, null, null)),
            mode = SchLayoutMode.authoritative,
        )
        val p = plan(emptyMap(), editable = true, opts(admin = true, layout))
        assertEquals(listOf("venue", "title"), p.filter { it.hidden == null }.map { it.name })
        // Every field the layout does not list follows, as left out by it -- whatever else might have hidden it.
        assertEquals(
            listOf("rainPlan", "adminNote", "total", "contact", "guests", "extra"),
            p.drop(2).map { it.name },
        )
        assertEquals(setOf(FieldHidden.notInLayout), p.drop(2).map { it.hidden }.toSet())
    }

    @Test
    fun aFieldBelongsToTheNamedTypeThatDeclaresIt() {
        fun owner(path: String) = fieldOwner("client.demo.Request", request, path).let { it.typeName to it.schemaPath }
        assertEquals("client.demo.Request" to listOf(SCH.properties, "title"), owner("title"))
        // Into a referenced type: that type now owns the field, and the path starts over inside it.
        assertEquals("client.demo.Contact" to listOf(SCH.properties, "email"), owner("contact.email"))
        // Through an array of a referenced type, an element index ignored.
        assertEquals("client.demo.Contact" to listOf(SCH.properties, "email"), owner("guests[0].email"))
        // An inline object stays with its parent.
        assertEquals(
            "client.demo.Request" to listOf(SCH.properties, "extra", SCH.properties, "note"),
            owner("extra.note"),
        )
    }

    @Test
    fun anAddressReadsAsNamesAndExtendsIntoItsBody() {
        val trait = DesignAddress(CCT.traitDef, "eventRequest", CCT.dataSchema, DesignOrigin.stored.name, "designDemo")
        val field = trait.below(listOf(SCH.properties, "venue"))
        assertEquals("dataSchema.properties.venue", field.path)
        assertEquals("trait eventRequest › venue", addressLine(field))
        assertEquals("type kdr.Thing", addressLine(DesignAddress(CCT.schemaDef, "kdr.Thing", null, "global", null)))
    }

    @Test
    fun provenanceIsOneSentenceSharedOrTheClientsOwnWithAnyAlteration() {
        fun at(origin: DesignOrigin, config: String?, alteredBy: DesignLayer? = null) =
            DesignAddress(CCT.schemaDef, "x.Thing", null, origin.name, config, alteredBy)
        assertEquals("This client's own, declared in its configuration (designDemo).", provenanceText(at(DesignOrigin.stored, "designDemo")))
        assertEquals("This client's own, declared in code (acmeClient).", provenanceText(at(DesignOrigin.source, "acmeClient")))
        // An overlay of the code's (issue #1670): the client's change, not its own whole.
        assertEquals(
            "This client's change to its code, stored in its configuration (createTalk).",
            provenanceText(DesignAddress(CCT.workflowDef, "createTalk", null, DesignOrigin.stored.name, "createTalk", changesCode = true)),
        )
        assertEquals("Shared by every client, from coreTraits.", provenanceText(at(DesignOrigin.global, "coreTraits")))
        assertEquals("Shared by every client, from the platform.", provenanceText(at(DesignOrigin.global, null)))
        assertEquals(
            "Shared by every client, from sampleTraits; altered for this client in code (acmeClient).",
            provenanceText(at(DesignOrigin.global, "sampleTraits", DesignLayer(DesignOrigin.source.name, "acmeClient"))),
        )
        // The alteration rides below the address into a field, so a field reads the same as its type.
        val field = at(DesignOrigin.global, "coreTraits", DesignLayer(DesignOrigin.stored.name, "copy")).below(listOf("name"))
        assertEquals("Shared by every client, from coreTraits; altered for this client in its configuration (copy).", provenanceText(field))
    }

    @Test
    fun theAuthoredEntryIsReadAtAnAddressAndItsLayoutEntryBesideIt() {
        val body = mapOf(
            SCH.properties to mapOf("venue" to mapOf(SCH.type to SCT.string)),
            SCH.layout to mapOf("schemaFields" to listOf(mapOf("field" to "venue", "label" to "Venue"))),
        )
        val entry = mapOf(CCT.traitId to "eventRequest", CCT.dataSchema to body)
        assertEquals(mapOf(SCH.type to SCT.string), subtreeAt(entry, "dataSchema.properties.venue"))
        assertNull(subtreeAt(entry, "dataSchema.properties.missing"))
        assertEquals("Venue", layoutEntryIn(body, "venue")?.get("label"))
        assertNull(layoutEntryIn(body, "title"))
    }

    @Test
    fun theBackendsBlockIsReadAndAnOrdinaryViewHasNone() {
        assertNull(parseWfDesign(null))
        val design = parseWfDesign(
            mapOf(
                DSV.workflow to mapOf(DSV.slot to CCT.workflowDef, DSV.key to "requestEvent", DSV.origin to "stored"),
                DSV.types to mapOf(
                    "client.demo.Request" to mapOf(DSV.slot to CCT.traitDef, DSV.key to "eventRequest", DSV.path to CCT.dataSchema),
                    "kdr.core.NameData" to mapOf(
                        DSV.slot to CCT.traitDef, DSV.key to "kdr:name", DSV.origin to "global", DSV.config to "coreTraits",
                        DSV.alteredBy to mapOf(DSV.origin to "stored", DSV.config to "copy"),
                    ),
                    "broken" to mapOf(DSV.key to "noSlot"),
                ),
            ),
        )!!
        assertEquals("requestEvent", design.workflow?.key)
        assertEquals(DesignOrigin.stored.name, design.workflow?.origin)
        assertEquals(setOf("client.demo.Request", "kdr.core.NameData"), design.types.keys)
        // An origin left out reads as global, the cautious answer: nothing claims it is the client's own.
        assertEquals(DesignOrigin.global.name, design.types.getValue("client.demo.Request").origin)
        assertNull(design.types.getValue("client.demo.Request").alteredBy)
        val altered = design.types.getValue("kdr.core.NameData").alteredBy
        assertEquals("copy", altered?.config)
        assertEquals(DesignOrigin.stored.name, altered?.origin)
    }

    // --- editing a field's copy for the workflow (issue #984) ---

    @Test
    fun theBlocksEditFactsAreRead() {
        val design = parseWfDesign(
            mapOf(
                DSV.canEdit to true,
                DSV.basedOn to "abc123",
                DSV.layoutEdits to mapOf(
                    "client.demo.Request" to mapOf(
                        "title" to mapOf(
                            DSV.entry to mapOf("field" to "title", "label" to "Name it"),
                            DSV.inherited to mapOf("field" to "title", "label" to "Title"),
                            DSV.inheritedChanged to true,
                        ),
                    ),
                ),
            ),
        )!!
        assertEquals(true, design.canEdit)
        assertEquals("abc123", design.basedOn)
        val edit = design.layoutEdit("client.demo.Request", "title")!!
        assertEquals("Name it", edit.entry["label"])
        assertEquals("Title", edit.inherited?.get("label"))
        assertEquals(true, edit.inheritedChanged)
        assertNull(design.layoutEdit("client.demo.Request", "venue"))
        // An ordinary block says nothing about editing, and offers none.
        assertEquals(false, parseWfDesign(emptyMap<String, Any?>())!!.canEdit)
    }

    @Test
    fun anApprovalsOwnLayoutsAreReadAndEditedAsItsOwn() {
        // Issue #1875: the block's approvals each say what that approval lays out its own way; scoped to one, the block
        // reads its edits in place of the workflow's, and keeps the workflow's stamp and editing rule.
        val title = mapOf("title" to mapOf(DSV.entry to mapOf("field" to "title", "label" to "Workflow's")))
        val design = parseWfDesign(
            mapOf(
                DSV.canEdit to true,
                DSV.basedOn to "abc123",
                DSV.layoutEdits to mapOf("client.demo.Request" to title),
                DSV.approvals to mapOf(
                    "accept" to mapOf(
                        DSV.layoutEdits to mapOf(
                            "client.demo.Request" to mapOf("venue" to mapOf(DSV.entry to mapOf("field" to "venue", "label" to "Where"))),
                        ),
                        DSV.shownFields to mapOf("client.demo.Request" to listOf("venue")),
                    ),
                ),
            ),
        )!!
        val accept = design.forApproval("accept")
        assertEquals("Where", accept.layoutEdit("client.demo.Request", "venue")?.entry?.get("label"))
        assertNull(accept.layoutEdit("client.demo.Request", "title"))
        assertEquals(listOf("venue"), accept.shownFields["client.demo.Request"])
        assertEquals("abc123", accept.basedOn)
        assertEquals(true, accept.canEdit)
        // An approval with none of its own starts with none, not the workflow's.
        assertNull(design.forApproval("other").layoutEdit("client.demo.Request", "title"))
        // No approval is the workflow's own.
        assertEquals("Workflow's", design.forApproval(null).layoutEdit("client.demo.Request", "title")?.entry?.get("label"))
        // A session scoped to the approval names it, and words its overrides as the approval's.
        val session = DesignSession(design, null, {}, showAllIds = false, showHidden = false).forApproval("accept")
        assertEquals("accept", session.approvalTask)
        assertEquals("this approval", session.overrideWords.owner)
        assertEquals("this workflow", DesignSession(design, null, {}, showAllIds = false, showHidden = false).overrideWords.owner)
        assertEquals("accept", shownFieldsBody("review", "client.demo.Request", null, "abc123", null, "accept")[DSV.taskId])
    }

    @Test
    fun aSavedEntryTakesTheFormsCopyAndKeepsWhatTheFormDoesNotOffer() {
        val start = mapOf("field" to "title", "label" to "Title", "hint" to "Short", "defaultMode" to "offer")
        val out = copyEntryFrom(start, "title", mapOf("label" to " Name it ", "description" to "What people call it", "hint" to ""))
        assertEquals(
            mapOf("field" to "title", "label" to "Name it", "defaultMode" to "offer", "description" to "What people call it"),
            out,
        )
        // Starting from nothing, the field is still named.
        assertEquals(mapOf("field" to "venue", "label" to "Where"), copyEntryFrom(emptyMap(), "venue", mapOf("label" to "Where")))
    }

    @Test
    fun anOverridesPathQuotesTheDottedTypeName() {
        assertEquals(
            "definition.types[\"client.demo.Request\"].g-layout.schemaFields[title]",
            overridePath("client.demo.Request", "title"),
        )
    }

    // --- the shared editor (issue #1029) ---

    private val sharedRead = mapOf(
        DSV.usedBy to listOf(
            mapOf(DSV.workflowId to "requestEvent", DSV.label to "Request an event"),
            mapOf(DSV.workflowId to "reviewEvent", DSV.label to "Event request"),
        ),
        DSV.variantFields to mapOf("title" to listOf("requestEvent")),
        DSV.canEditShared to true,
        DSV.sharedBasedOn to "abc123",
    )

    @Test
    fun sharedFactsAreReadAndAWorkflowsReadHasNone() {
        val facts = parseSharedFacts(sharedRead)!!
        assertEquals(true, facts.canEdit)
        assertEquals("abc123", facts.basedOn)
        assertEquals("Used by 2 workflows: Request an event, Event request.", usedByText(facts.usedBy))
        assertNull(parseSharedFacts(mapOf(DSV.entry to emptyMap<String, Any?>())))
        assertEquals("Not used by any workflow yet.", usedByText(emptyList()))
    }

    @Test
    fun aWorkflowWithItsOwnCopyIsNamedForTheFieldItOverrides() {
        val facts = parseSharedFacts(sharedRead)!!
        assertEquals(
            "Request an event keeps its own copy of this field, so a shared change to its copy will not show there.",
            variantNote(facts, "title"),
        )
        assertNull(variantNote(facts, "venue"))
    }

    @Test
    fun choicesBecomeRowsAndRowsTheChoicesSent() {
        val schema = mapOf(SCH.options to listOf(mapOf(SCH.label to "At the office", SCH.value to "office")))
        val rows = choiceRowsOf(schema)!!
        assertEquals(listOf("office"), rows.map { it.value })
        assertNull(choiceRowsOf(mapOf(SCH.type to "string")))
        val sent = sharedOptionsPayload(rows + ChoiceRow(" park ", "", isNew = true) + ChoiceRow("", "blank", isNew = true))
        assertEquals(
            listOf(mapOf(SCH.value to "office", SCH.label to "At the office"), mapOf(SCH.value to "park", SCH.label to "park")),
            sent,
        )
    }

    @Test
    fun copyIsSentOnlyWhenItChanged() {
        val start = mapOf(SL.label to "Venue", SL.hint to "Where.")
        assertEquals(false, copyChanged(start, mapOf(SL.label to "Venue", SL.description to "", SL.hint to "Where. ")))
        assertEquals(true, copyChanged(start, mapOf(SL.label to "Place", SL.description to "", SL.hint to "Where.")))
        // A field with no entry and nothing typed has nothing to send.
        assertEquals(false, copyChanged(emptyMap(), mapOf(SL.label to "", SL.description to "", SL.hint to "")))
    }

    // --- what a blank copy input stands for (issue #1039) ---

    private val fallbackTypes = parseSchemaTypes(
        mapOf(
            "client.demo.Fallbacks" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "phone" to mapOf(SCH.type to SCT.string, SCH.title to "Phone number", SCH.description to "A number to call."),
                    "catering" to mapOf(SCH.type to SCT.boolean),
                    "attendees" to mapOf(SCH.type to SCT.integer, SCH.minimum to 1, SCH.maximum to 200),
                ),
            ),
        ),
    ).getValue("client.demo.Fallbacks")

    private fun fallback(key: String, field: String) = copyFallback(key, field, fallbackTypes.properties.getValue(field))

    @Test
    fun aBlankLabelIsTheFieldsTitleOrItsNameMadeReadable() {
        assertEquals("Phone number", fallback(SL.label, "phone").text)
        assertEquals("Blank: forms show the field's own title.", fallback(SL.label, "phone").note)
        assertEquals("Catering", fallback(SL.label, "catering").text)
        assertEquals("Blank: forms show a label made from the field's name.", fallback(SL.label, "catering").note)
    }

    @Test
    fun aBlankDescriptionIsTheFieldsOwnOrNone() {
        assertEquals("A number to call.", fallback(SL.description, "phone").text)
        assertEquals("Blank: forms show the field's own description.", fallback(SL.description, "phone").note)
        assertNull(fallback(SL.description, "catering").text)
        assertEquals("Blank: forms show no description.", fallback(SL.description, "catering").note)
    }

    @Test
    fun aBlankHintIsTheRangeTheBoundsGiveOrNone() {
        assertEquals("From 1 to 200", fallback(SL.hint, "attendees").text)
        assertEquals("Blank: forms show the field's range.", fallback(SL.hint, "attendees").note)
        assertNull(fallback(SL.hint, "phone").text)
        assertEquals("Blank: forms show no hint.", fallback(SL.hint, "phone").note)
    }

    // --- a list's entry label (issue #1748) ---

    private val listTypes = parseSchemaTypes(
        mapOf(
            "client.demo.Lists" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "speakers" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.kObject)),
                    "topics" to mapOf(
                        SCH.type to SCT.array,
                        SCH.items to mapOf(SCH.type to SCT.string, SCH.options to listOf("a", "b")),
                    ),
                    "title" to mapOf(SCH.type to SCT.string),
                    "tags" to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.string)),
                    "visits" to mapOf(
                        SCH.type to SCT.array,
                        SCH.items to mapOf(
                            SCH.type to SCT.kObject,
                            SCH.properties to mapOf("year" to mapOf(SCH.type to SCT.integer)),
                            SCH.required to listOf("year"),
                            SCH.primaryKey to listOf("year"),
                        ),
                    ),
                ),
            ),
        ),
    ).getValue("client.demo.Lists")

    @Test
    fun onlyAListOfEntriesIsOfferedAnEntryLabel() {
        val props = listTypes.properties
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint, SL.entryLabel), editableCopyKeys(props.getValue("speakers")))
        // A list of choices is one control; a plain field has no entries.
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint), editableCopyKeys(props.getValue("topics")))
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint), editableCopyKeys(props.getValue("title")))
        // Where a form heads the entries otherwise, the row would change nothing: a keyed entry reads as its key, and a
        // list of single values draws no heading.
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint), editableCopyKeys(props.getValue("visits")))
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint), editableCopyKeys(props.getValue("tags")))
        assertEquals("Entry label", humanizeFieldName(SL.entryLabel))
        // A list its layout draws as a grid heads no entries (issue #1953), and the load refuses a label beside it.
        assertEquals(listOf(SL.label, SL.description, SL.readDescription, SL.hint), editableCopyKeys(props.getValue("speakers"), SLLA.grid))
        assertEquals(SL.entryLabel, editableCopyKeys(props.getValue("speakers"), SLLA.entries).last())
    }

    @Test
    fun aBlankReadDescriptionIsWhatAFormBeingReadShows() {
        // Issue #1876: an entered field shows no description where it is read; a field nobody enters keeps its own.
        val title = listTypes.properties.getValue("title")
        assertEquals(null, copyFallback(SL.readDescription, "title", title).text)
        assertEquals("Blank: a form being read shows no description.", copyFallback(SL.readDescription, "title", title).note)
        assertEquals("Read description", humanizeFieldName(SL.readDescription))
    }

    @Test
    fun aBlankEntryLabelIsTheFormsOwnHeading() {
        val speakers = listTypes.properties.getValue("speakers")
        val shipped = copyFallback(SL.entryLabel, "speakers", speakers)
        // The template is what is typed, so it is the placeholder; the note says what forms read.
        assertEquals($$"Entry ${n}", shipped.text)
        assertEquals($$"Blank: forms head the entries Entry 1, Entry 2, and so on. Write ${n} where the entry's number goes.", shipped.note)
        // A client's copy rewords it.
        val reworded = copyFallback(SL.entryLabel, "speakers", speakers, entryLabel = $$"Item ${n}")
        assertEquals($$"Item ${n}", reworded.text)
        assertTrue(reworded.note.startsWith("Blank: forms head the entries Item 1, Item 2"))
    }

    @Test
    fun aSavedEntryLabelIsKeptOrClearedLikeTheOtherCopy() {
        val start = mapOf(SL.field to "speakers", SL.label to "Speakers", SL.entryLabel to $$"Speaker ${n}")
        val keys = editableCopyKeys(listTypes.properties.getValue("speakers"))
        val values = keys.associateWith { start[it].orEmpty() }
        assertEquals(false, copyChanged(start, values))
        val renamed = values + (SL.entryLabel to $$"Co-speaker ${n}")
        assertEquals(true, copyChanged(start, renamed))
        assertEquals($$"Co-speaker ${n}", copyEntryFrom(start, "speakers", renamed)[SL.entryLabel])
        // Blank, the key goes, and the form says its own heading again.
        val cleared = copyEntryFrom(start, "speakers", values + (SL.entryLabel to ""))
        assertEquals(mapOf(SL.field to "speakers", SL.label to "Speakers"), cleared)
        // Only copy is set from the editor's values: anything else there is no copy, and is not written.
        assertEquals(null, copyEntryFrom(start, "speakers", values + (SL.required to "true"))[SL.required])
        assertEquals(false, copyChanged(start, values + (SL.required to "true")))
        // An editor that does not offer it keeps it as stored, as it keeps every key it does not offer.
        val withoutIt = mapOf(SL.label to "Speakers", SL.description to "", SL.hint to "")
        assertEquals($$"Speaker ${n}", copyEntryFrom(start, "speakers", withoutIt)[SL.entryLabel])
    }

    @Test
    fun aFieldThatCannotTakeCopyIsReadWithItsReason() {
        val facts = parseSharedFacts(sharedRead + (DSV.sharedCopyRefusals to mapOf("phone" to "Not in its list.")))!!
        assertEquals(mapOf("phone" to "Not in its list."), facts.copyRefusals)
        assertEquals(emptyMap(), parseSharedFacts(sharedRead)!!.copyRefusals)
    }

    // --- removing a choice (issue #1040) ---

    @Test
    fun aRemovedChoiceIsLeftOutAndNamed() {
        val start = listOf(ChoiceRow("office", "At the office", false), ChoiceRow("hotel", "A hotel", false), ChoiceRow("park", "A park", false))
        val rows = listOf(start[0], ChoiceRow("venue", "A venue", isNew = true))
        assertEquals(listOf("hotel", "park"), removedChoiceValues(start, rows))
        assertEquals(listOf("office", "venue"), sharedOptionsPayload(rows).map { it[SCH.value] })
        assertEquals(emptyList(), removedChoiceValues(start, start))
        assertEquals(emptyList(), removedChoiceValues(null, rows))
    }

    @Test
    fun aRemovalIsSaidBeforeTheSave() {
        assertEquals("Removing hotel", removingPhrase(listOf("hotel")))
        assertEquals("Removing office, hotel and park", removingPhrase(listOf("office", "hotel", "park")))
        assertEquals(
            "Removing hotel: saving first checks whether the client's stored forms hold it.",
            removingNote(listOf("hotel")),
        )
        assertNull(removingNote(emptyList()))
    }

    @Test
    fun saveAnywayAcknowledgesTheImpactAndAPlainSaveDoesNot() {
        val options = listOf(mapOf<String, Any?>(SCH.value to "office", SCH.label to "At the office"))
        val plain = sharedFieldBody("client.demo.Request", "venue", null, options, "abc123", acknowledgeImpact = false)
        assertEquals(setOf(DSV.typeName, DSV.field, DSV.options, DSV.sharedBasedOn), plain.keys)
        val anyway = sharedFieldBody("client.demo.Request", "venue", null, options, "abc123", acknowledgeImpact = true)
        assertEquals(true, anyway[IMP.acknowledgeImpact])
    }

    // --- a workflow form's own requirements (issue #1048) ---

    private val requirementTypes = parseSchemaTypes(
        mapOf(
            "client.demo.Event" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "venue" to mapOf(
                        SCH.type to SCT.string,
                        SCH.options to listOf(
                            mapOf(SCH.value to "office", SCH.label to "At the office"),
                            mapOf(SCH.value to "hotel", SCH.label to "A hotel"),
                            mapOf(SCH.value to "park", SCH.label to "A park"),
                        ),
                    ),
                    "note" to mapOf(SCH.type to SCT.string, SCH.visibleWhen to "kdr:hasAdminLevel"),
                    "total" to mapOf(SCH.type to SCT.number, SCH.derived to true),
                ),
            ),
        ),
    ).getValue("client.demo.Event")
    private val venueType = requirementTypes.properties.getValue("venue").valueType

    @Test
    fun choiceRowsStartFromTheEntryOrOfferEverything() {
        val all = formChoiceRowsOf(venueType, emptyMap())!!
        assertEquals(listOf("office", "hotel", "park"), all.map { it.value })
        // Every label filled in from the schema's, ready to change: a customized list owns its copy.
        assertTrue(all.all { it.offered && it.label == it.schemaLabel })
        // Restated: the offered ones first, in the entry's order, with its labels; the rest after, not offered.
        val restated = formChoiceRowsOf(
            venueType,
            mapOf(SL.choices to listOf(mapOf(SL.value to "park", SL.label to "Outdoors"), mapOf(SL.value to "office"))),
        )!!
        assertEquals(listOf("park" to true, "office" to true, "hotel" to false), restated.map { it.value to it.offered })
        assertEquals("Outdoors", restated.first().label)
        // A restated choice with no label of its own, and one not offered, show the schema's.
        assertEquals("At the office", restated[1].label)
        assertEquals("A hotel", restated.last().label)
        assertNull(formChoiceRowsOf(requirementTypes.properties.getValue("note").valueType, emptyMap()))
        // Sourced choices (issue #1902) are none of a form's to restate, in the workflow's block and an approval's.
        val design = parseWfDesign(mapOf(DSV.sourcedFields to mapOf("client.demo.Event" to listOf("venue"))))!!
        for (block in listOf(design, design.forApproval("accept"))) {
            assertNull(formChoiceRowsOf(venueType, emptyMap(), block.isSourced("client.demo.Event", "venue")))
            assertFalse(block.isSourced("client.demo.Event", "note"))
        }
    }

    @Test
    fun theSavedEntryKeepsTheCopyAndWritesOnlyWhatTheFormAdds() {
        val start = mapOf(SL.field to "venue", SL.label to "Venue", SL.required to true)
        val copy = mapOf(SL.label to "Venue", SL.description to "", SL.hint to "")
        val everything = formChoiceRowsOf(venueType, emptyMap())!!
        // The schema's list as it is: no `choices`, so the form follows the schema's list. Unrequired: no key.
        assertEquals(mapOf(SL.field to "venue", SL.label to "Venue"), formEntryFrom(start, "venue", copy, required = false, rows = everything))
        // Customized -- one choice dropped, one relabeled -- the list is written in full, every label with it.
        val fewer = everything.map { if (it.value == "hotel") FormChoiceRow(it.value, it.schemaLabel, false, it.label) else it }
            .map { if (it.value == "park") FormChoiceRow(it.value, it.schemaLabel, true, " Outdoors ") else it }
        assertEquals(
            mapOf(
                SL.field to "venue", SL.label to "Venue", SL.required to true,
                SL.choices to listOf(
                    mapOf(SL.value to "office", SL.label to "At the office"),
                    mapOf(SL.value to "park", SL.label to "Outdoors"),
                ),
            ),
            formEntryFrom(start, "venue", copy, required = true, rows = fewer),
        )
        // A relabel alone customizes the list too; a label cleared takes the schema's back.
        val relabeled = everything.map { if (it.value == "office") FormChoiceRow(it.value, it.schemaLabel, true, "Head office") else it }
            .map { if (it.value == "hotel") FormChoiceRow(it.value, it.schemaLabel, true, "  ") else it }
        assertEquals(
            listOf("Head office", "A hotel", "A park"),
            formEntryFrom(start, "venue", copy, required = false, rows = relabeled)[SL.choices].toJsonListOfMaps().map { it[SL.label] },
        )
        assertEquals("A form offers at least one choice.", formChoicesProblem(everything.map { FormChoiceRow(it.value, it.schemaLabel, false, "") }))
        assertNull(formChoicesProblem(fewer))
    }

    @Test
    fun aFieldNobodyCouldAlwaysFillInIsNotOfferedRequired() {
        assertTrue(formRequiredUnavailable(requirementTypes.properties.getValue("note"))!!.contains("cannot see"))
        assertTrue(formRequiredUnavailable(requirementTypes.properties.getValue("total"))!!.contains("works this field out"))
        assertNull(formRequiredUnavailable(requirementTypes.properties.getValue("venue")))
    }

    @Test
    fun anotherClientsFormIsNamedOnEveryDesignViewCall() {
        assertEquals(mapOf(DSV.slot to "traitDef", DSV.key to "eventRequest"), definitionQuery("traitDef", "eventRequest", null))
        assertEquals("acme", definitionQuery("traitDef", "eventRequest", "acme")[DSV.client])
        assertEquals("acme", sharedFieldBody("client.acme.Event", "venue", null, null, "abc", acknowledgeImpact = false, client = "acme")[DSV.client])
        assertNull(sharedFieldBody("client.acme.Event", "venue", null, null, "abc", acknowledgeImpact = false)[DSV.client])
    }

    // --- shared wording: copy pulled from a fragment file (issue #1010) ---

    private val wordingRead = mapOf(
        DSV.pulledCopy to mapOf(
            "client.demo.Request" to mapOf(
                "title" to mapOf(
                    SL.description to mapOf(
                        DSV.mixed to false,
                        DSV.pulls to listOf(
                            mapOf(
                                COV.fileId to "formHelp", COV.namespaceField to "questionnaire", COV.key to "topicHelp",
                                COV.value to "Ours", COV.baseValue to "Shipped", COV.origin to "stored",
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun pulledCopyIsReadByTypeFieldAndSlot() {
        val slot = pulledCopyOf(wordingRead, "client.demo.Request", "title").getValue(SL.description)
        assertEquals(false, slot.mixed)
        val pull = slot.pulls.single()
        assertEquals("questionnaire.topicHelp", pull.name)
        assertEquals("Ours", pull.value)
        assertTrue(pulledCopyOf(wordingRead, "client.demo.Request", "venue").isEmpty())
        assertTrue(pulledCopyOf(null, "client.demo.Request", "title").isEmpty())
        assertNull(sharedWordingRefusalOf(wordingRead))
        assertEquals("Edit it from the sandbox.", sharedWordingRefusalOf(wordingRead + (DSV.sharedWordingRefusal to "Edit it from the sandbox.")))
    }

    @Test
    fun theSourceLineSaysWhoseWordingItIsAndHowFarAnEditReaches() {
        val ours = PulledKey("formHelp", "questionnaire", "topicHelp", "Ours", "Shipped", GedraConfigOrigin.stored.name, null)
        assertEquals(
            "Shared wording \"questionnaire.topicHelp\" (formHelp) \u2014 this client's own; shipped: \"Shipped\". " +
                "Used wherever that wording appears, in every workflow.",
            pulledSourceLine(ours),
        )
        val shipped = PulledKey("formHelp", "questionnaire", "topicHelp", "Shipped", "Shipped", null, null)
        assertTrue(pulledSourceLine(shipped).contains("the shipped wording"))
        val inSource = PulledKey("formHelp", "questionnaire", "topicHelp", "Source", "Shipped", GedraConfigOrigin.source.name, null)
        assertTrue(pulledSourceLine(inSource).contains("set in its code"))
        // Reset is the stored value's alone: back to the source wording when it overrides one, else to shipped.
        assertEquals("Back to shipped", pulledResetLabel(ours))
        assertEquals("Back to the code's wording", pulledResetLabel(PulledKey("f", "n", "k", "Ours", "Shipped", GedraConfigOrigin.stored.name, "Source")))
        assertNull(pulledResetLabel(shipped))
        assertNull(pulledResetLabel(inSource))
    }

    @Test
    fun anInheritedPullReadsAsItsWordsAndAMixedSlotAsWritten() {
        val slot = pulledCopyOf(wordingRead, "client.demo.Request", "title").getValue(SL.description)
        assertEquals("Ours (shared wording questionnaire.topicHelp)", inheritedCopyText("%{@t(\"questionnaire.topicHelp\")}", slot))
        assertEquals("Plain", inheritedCopyText("Plain", null))
        assertEquals("%{@t(\"a.b\")} and more", inheritedCopyText("%{@t(\"a.b\")} and more", PulledSlot(true, slot.pulls)))
    }

    @Test
    fun aSharedWordingSaveNamesTheKeyAndTheFormsClient() {
        val pull = PulledKey("formHelp", "questionnaire", "topicHelp", "Ours", "Shipped", null, null)
        assertEquals(
            mapOf(COV.fileId to "formHelp", COV.namespaceField to "questionnaire", COV.key to "topicHelp", COV.value to "New"),
            sharedWordingRequest(pull, "New", null),
        )
        val reset = sharedWordingRequest(pull, null, "acme")
        assertEquals("acme", reset[COV.client])
        assertTrue(COV.value !in reset)
    }

    // --- page-level copy (issue #1070) ---

    private val task = WfTaskView("describe", "Describe it", emptyList(), listOf(WfSaveView("submit", "Send", "create")))

    /** A workflow definition read: the authored entry, and which labels pull a fragment key. */
    private val workflowRead = mapOf(
        DSV.entry to mapOf(
            CCT.definition to mapOf(
                WFD.label to "Plan an event",
                WFD.tasks to listOf(
                    mapOf(
                        WFD.id to "describe",
                        WFD.label to """%{@t("wf.describe.label")}""",
                        WFD.saves to listOf(mapOf(WFD.id to "submit", WFD.label to "Send")),
                    ),
                ),
            ),
        ),
        DSV.pulledLabels to mapOf(
            DSV.tasks to mapOf(
                "describe" to mapOf(
                    DSV.mixed to false,
                    DSV.pulls to listOf(mapOf(COV.fileId to "wf", COV.namespaceField to "describe", COV.key to "label", COV.value to "Describe it")),
                ),
            ),
        ),
    )

    @Test
    fun aLabelIsTheWorkflowsTaskOrSaveAndReadsAsWrittenOrAsItsPull() {
        val own = labelSlotOf(DesignTarget.Workflow)!!
        val ofTask = labelSlotOf(DesignTarget.Task(task))!!
        val ofSave = labelSlotOf(DesignTarget.Save(task, task.saves.single()))!!
        assertEquals(listOf("Page title", "Task label", "Button label"), listOf(own.title, ofTask.title, ofSave.title))
        assertTrue(own.optional && !ofTask.optional && !ofSave.optional)
        assertNull(labelSlotOf(DesignTarget.Trait(WfTraitView("t", true, request, "client.demo.Request", null))))
        assertEquals(listOf("task:describe", "save:describe:submit"), listOf(DesignTarget.Task(task).id, DesignTarget.Save(task, task.saves.single()).id))

        assertEquals("Plan an event", writtenLabel(workflowRead, own))
        assertEquals("""%{@t("wf.describe.label")}""", writtenLabel(workflowRead, ofTask))
        assertEquals("Send", writtenLabel(workflowRead, ofSave))
        assertNull(writtenLabel(null, own))
        // Only the task's label pulls; it reads as its key.
        assertNull(pulledLabelOf(workflowRead, own))
        assertEquals("describe.label", pulledLabelOf(workflowRead, ofTask)?.pulls?.single()?.name)
        assertNull(pulledLabelOf(workflowRead, ofSave))
    }

    @Test
    fun aBlankLabelIsTheGenericTitleOnlyForThePageAndIsSentAsAbsent() {
        // The generic title the page falls back to: a core details edit's, or a creation's.
        assertEquals("Edit form", labelFallback(LabelSlot(null, null), isEdit = true).text)
        assertEquals("New form", labelFallback(LabelSlot(null, null), isEdit = false).text)
        assertNull(labelFallback(LabelSlot("describe", null), isEdit = true).text)
        val clear = labelEditBody("request", LabelSlot(null, null), "  ", "stamp", null)
        assertTrue(DSV.label !in clear)
        assertEquals("stamp", clear[DSV.basedOn])
        val save = labelEditBody("request", LabelSlot("describe", "submit"), " Send it ", "stamp", "acme")
        assertEquals(listOf("describe", "submit", "Send it", "acme"), listOf(save[DSV.taskId], save[DSV.saveId], save[DSV.label], save[DSV.client]))
    }

    @Test
    fun aHeadingIsReadFromTheLayoutAndFallsBackToTheTitleOrTheTraitId() {
        assertEquals("Trip", headingIn(mapOf(SCH.layout to mapOf(SL.label to "Trip"))))
        assertNull(headingIn(mapOf(SCH.type to SCT.kObject)))
        val untitled = headingFallback(WfTraitView("eventRequest", true, request, "client.demo.Request", null))
        assertEquals("Event request", untitled.text)
        assertEquals("Blank: the section shows a heading made from the trait's id.", untitled.note)
        val titledType = parseSchemaTypes(mapOf("t.Trip" to mapOf(SCH.type to SCT.kObject, SCH.title to "Trip"))).getValue("t.Trip")
        val titled = headingFallback(WfTraitView("eventRequest", true, titledType, "t.Trip", null))
        assertEquals("Trip", titled.text)
        assertEquals("Blank: the section shows its type's own title.", titled.note)
        val read = mapOf(DSV.pulledHeadings to mapOf("client.demo.Request" to mapOf(DSV.mixed to true, DSV.pulls to emptyList<Any?>())))
        assertEquals(true, pulledHeadingOf(read, "client.demo.Request")?.mixed)
        assertNull(pulledHeadingOf(read, "client.demo.Contact"))
        // The workflow's own heading is stamped against the workflow; the shared one against the definition's entry.
        val own = headingEditBody("request", "client.demo.Request", "Trip", " Where you went. ", "wfStamp", null)
        assertEquals("wfStamp", own[DSV.basedOn])
        assertEquals("Where you went.", own[DSV.description])
        val shared = headingEditBody(null, "client.demo.Request", "", " ", "entryStamp", null)
        assertEquals("entryStamp", shared[DSV.sharedBasedOn])
        assertTrue(DSV.workflowId !in shared && DSV.label !in shared && DSV.description !in shared)
    }

    @Test
    fun anIntroductionIsReadBesideTheHeading() {
        assertEquals("Where you went.", introIn(mapOf(SCH.layout to mapOf(SL.label to "Trip", SL.description to "Where you went."))))
        assertNull(introIn(mapOf(SCH.layout to mapOf(SL.label to "Trip"))))
        val read = mapOf(DSV.pulledIntros to mapOf("client.demo.Request" to mapOf(DSV.mixed to false, DSV.pulls to emptyList<Any?>())))
        assertEquals(false, pulledIntroOf(read, "client.demo.Request")?.mixed)
        assertNull(pulledIntroOf(read, "client.demo.Contact"))
        // An override of the introduction alone: no heading of the workflow's own.
        val design = parseWfDesign(
            mapOf(
                DSV.headingEdits to mapOf(
                    "client.demo.Request" to mapOf(
                        DSV.description to "Ours.", DSV.inheritedDescription to "Shared.", DSV.inheritedChanged to false,
                    ),
                ),
            ),
        )!!
        val edit = design.headingEdits.getValue("client.demo.Request")
        assertNull(edit.label)
        assertEquals("Ours." to "Shared.", edit.description to edit.inheritedDescription)
    }

    @Test
    fun theBlocksHeadingEditsAreRead() {
        val design = parseWfDesign(
            mapOf(DSV.headingEdits to mapOf("client.demo.Request" to mapOf(DSV.label to "Trip", DSV.inheritedChanged to true))),
        )!!
        val edit = design.headingEdits.getValue("client.demo.Request")
        assertEquals("Trip", edit.label)
        assertNull(edit.inherited)
        assertTrue(edit.inheritedChanged)
    }

    // --- which fields a form shows (issue #1071) ---

    private val questions: SchType = parseSchemaTypes(
        mapOf(
            "client.demo.Q" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "name" to mapOf(SCH.type to SCT.string, SCH.title to "Your name"),
                    "q1" to mapOf(SCH.type to SCT.string),
                    "q2" to mapOf(SCH.type to SCT.string),
                    "q3" to mapOf(SCH.type to SCT.string),
                ),
                SCH.required to listOf("name"),
            ),
        ),
    ).getValue("client.demo.Q")

    @Test
    fun theChecklistListsTheShownFieldsFirstAndLocksWhatMustStay() {
        val layout = SchLayout(null, null, listOf(SchLayoutField("q2", "Second", null, null, required = true)), mode = SchLayoutMode.authoritative)
        val rows = shownFieldRows(questions, layout, listOf("q2", "name"))
        assertEquals(listOf("q2", "name", "q1", "q3"), rows.map { it.name })
        assertEquals(listOf(true, true, false, false), rows.map { it.shown })
        assertEquals(listOf("Second", "Your name", "Q1", "Q3"), rows.map { it.label })
        // The data requires `name`; this form requires `q2`; the rest may come and go.
        assertTrue(rows[0].locked!!.contains("form requires"))
        assertTrue(rows[1].locked!!.contains("data requires"))
        assertNull(rows[2].locked)
        // Filtered by name or label.
        assertEquals(listOf("q2"), rows.filter { shownFieldMatches(it, "SECOND") }.map { it.name })
        assertEquals(4, rows.count { shownFieldMatches(it, " ") })
    }

    @Test
    fun theSwitchIsOfferedOnlyToACallerTheBackendAnswers() {
        // A client's administrator, or one of every client: `administersClient` is true for both (issue #1577).
        assertTrue(designSwitchOffered(ShellFacts(reach = CallerReach(managesUsers = true, administersClient = true))))
        assertTrue(
            designSwitchOffered(
                ShellFacts(reach = CallerReach(managesUsers = true, allClients = true, administersClient = true)),
            ),
        )
        // A `public` administrator manages users but administers no client; the backend would ignore the switch.
        assertFalse(designSwitchOffered(ShellFacts(reach = CallerReach(managesUsers = true))))
        assertFalse(designSwitchOffered(ShellFacts(reach = CallerReach(editsClient = true))))
        assertFalse(designSwitchOffered(ShellFacts()))
    }

    @Test
    fun aShownFieldsEditSendsTheListOrNothingToStopChoosing() {
        assertEquals(listOf("q1"), shownFieldsBody("partA", "client.demo.Q", listOf("q1"), "stamp", null)[DSV.fields])
        assertTrue(DSV.fields !in shownFieldsBody("partA", "client.demo.Q", null, "stamp", "acme"))
        val design = parseWfDesign(mapOf(DSV.shownFields to mapOf("client.demo.Q" to listOf("q2", "q1"))))!!
        assertEquals(listOf("q2", "q1"), design.shownFields["client.demo.Q"])
    }

    @Test
    fun inspectorWidthIsHeldBetweenItsMinimumAndTheFormsRoom() {
        // Issue #1617: dragged too narrow, too wide, or within the range, in a 1600px window (1120px at most).
        assertEquals(DVI.minWidth, inspectorWidthFor(100, 1600))
        assertEquals(700, inspectorWidthFor(700, 1600))
        assertEquals(1600 - DVI.formRoom, inspectorWidthFor(1500, 1600))
        // A window too narrow to spare both still keeps the inspector at its minimum.
        assertEquals(DVI.minWidth, inspectorWidthFor(600, 700))
    }

    @Test
    fun aJsonBlockStartsAtItsLinesWithoutWrapping() {
        // Issue #1617: a long line counts as one, since the block does not wrap.
        assertEquals(3, jsonBlockRowsFor("{\n  \"a\": \"${"x".repeat(500)}\"\n}"))
        assertEquals(DVI.jsonRows, jsonBlockRowsFor((1..40).joinToString("\n")))
    }

    @Test
    fun thePageIsDrawnForAFtype() {
        // Issue #1903: the form's own type first, as no choice, then none, then the others.
        val types = listOf("lead" to "Lead", "video" to "Video").map { (id, label) -> mapOf(FTYPE.ftypeId to id, FTYPE.label to label) }
        val design = parseWfDesign(mapOf(DSV.ftypes to types, DSV.ownFtype to "lead"))!!
        assertEquals(
            listOf("This form's type (Lead)" to "", "No type" to DSV.noFtype, "Video" to "video"),
            drawnFtypeChoices(design, isEdit = true),
        )
        assertNull(drawnFtypeNote(design))
        val fresh = parseWfDesign(mapOf(DSV.ftypes to types, DSV.drawnFtype to "video"))!!
        assertEquals(
            listOf("A new form (no type)" to "", "Lead" to "lead", "Video" to "video"), drawnFtypeChoices(fresh, isEdit = false),
        )
        assertEquals("Drawn as a form of the type Video, so nothing is saved from here.", drawnFtypeNote(fresh))
        assertEquals(
            "Drawn as a form with no type, so nothing is saved from here.",
            drawnFtypeNote(parseWfDesign(mapOf(DSV.ftypes to types, DSV.drawnFtype to DSV.noFtype))),
        )
        // A form of a type no longer defined is called by its id.
        val gone = parseWfDesign(mapOf(DSV.ftypes to types, DSV.ownFtype to "old"))!!
        assertEquals("This form's type (old)" to "", drawnFtypeChoices(gone, isEdit = true).first())
        // Any other workflow has none to choose, and an approval's block keeps them.
        assertEquals(emptyList(), parseWfDesign(emptyMap<String, Any?>())!!.ftypes)
        assertEquals("video", fresh.forApproval("review").drawnFtype)
    }
}
