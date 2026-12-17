package com.dynamicruntime.embed

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GSRC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WSF
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.webapp.ApiError
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A form that edits one that exists (issue #2029): the plan of an `edit` save, the controls filled from the form's data,
 * the page's lists closed up, and the calls a submit makes -- engaging a `normal` workflow's form once, then saving.
 */
@OptIn(DelicateCoroutinesApi::class)
class EmbedSendTest {
    private val formId = "gd.fd.grants.7"

    /** A normal workflow's view asked against a form: a task listing a budget's lines, with the form's current lines. */
    private fun viewResults(engaged: Boolean, lines: List<Map<String, Any?>> = emptyList()): Map<String, Any?> = mapOf(
        WVF.found to true,
        WFD.workflowId to "budget",
        WFD.entry to "normal",
        WVF.engaged to engaged,
        SCH.dDefs to mapOf(
            "t.Budget" to mapOf(
                SCH.type to "object",
                SCH.properties to mapOf(
                    "lines" to mapOf(
                        SCH.type to "array",
                        SCH.items to mapOf(
                            SCH.type to "object",
                            SCH.properties to mapOf("item" to mapOf(SCH.type to "string"), "cost" to mapOf(SCH.type to "integer")),
                            SCH.required to listOf("item"),
                        ),
                    ),
                ),
                SCH.required to listOf("lines"),
            ),
        ),
        WFD.tasks to listOf(
            mapOf(
                WFD.id to "list",
                WFD.traits to listOf(mapOf(WFD.traitId to "budget", WFD.required to true, WVF.schemaRef to "#/\$defs/t.Budget")),
                WFD.saves to listOf(mapOf(WFD.id to "saveBudget", WFD.kind to "edit")),
                WVF.entries to listOf(mapOf(GE.traitId to "budget", GE.data to mapOf("lines" to lines))),
            ),
        ),
    )

    private fun planFor(engaged: Boolean, lines: List<Map<String, Any?>> = emptyList()): EmbedPlan =
        planOf(embedViewOf(viewResults(engaged, lines))!!, null, null, null, formId)

    /** Calls that record what was asked of them, and answer as [onSave] says. */
    private class Recorded(val onSave: (Map<String, Map<String, Any?>>) -> Map<String, Any?>) : FormCalls {
        val log = mutableListOf<String>()
        var sent: Map<String, Map<String, Any?>>? = null
        var fields: Map<String, Set<String>>? = null

        override suspend fun engage(client: String, workflowId: String, gedraId: String) {
            log.add("engage $client $workflowId $gedraId")
        }

        override suspend fun save(client: String, plan: EmbedPlan, check: FormCheck): Map<String, Any?> {
            log.add("save $client ${plan.workflowId} ${plan.taskId} ${plan.saveId} ${plan.gedraId}")
            sent = check.entries
            fields = check.fields
            return onSave(check.entries)
        }
    }

    /** Sends [values] from a page whose controls are theirs, each of them holding something. */
    private suspend fun send(calls: FormCalls, plan: EmbedPlan, values: Map<String, Any?>): FormSent =
        sendForm(calls, "grants", plan, values, PageNames(values.keys))

    private fun check(plan: EmbedPlan, values: Map<String, Any?>): FormCheck = checkPage(plan, values, PageNames(values.keys))

    private val savedEdit: (Map<String, Map<String, Any?>>) -> Map<String, Any?> = { mapOf(WSF.saved to true, GDF.gedraId to formId) }

    @Test
    fun aFormWithAnIdPlansTheTasksEditSave() {
        val plan = planFor(engaged = true, lines = listOf(mapOf("item" to "Paint", "cost" to 120L)))
        assertEquals(Triple("list", "saveBudget", formId), Triple(plan.taskId, plan.saveId, plan.gedraId))
        assertFalse(plan.engage)
        assertEquals(mapOf("budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120L)))), plan.current)
        // Not engaged yet, the form is engaged before it saves.
        assertTrue(planFor(engaged = false).engage)
        // Without an id, the same view has nothing that creates a form.
        assertFailsWith<IllegalStateException> { planOf(embedViewOf(viewResults(true))!!, null, null, null) }
    }

    @Test
    fun anEditSaveSendsTheFormsIdAndNamesItInTheItem() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val values = mapOf("budget.lines[0].item" to "Paint", "budget.lines[0].cost" to "120")
        val sent = send(calls, planFor(engaged = true), values)
        assertEquals(listOf("save grants budget list saveBudget $formId"), calls.log)
        assertEquals(mapOf("budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120L)))), calls.sent)
        assertEquals(mapOf(GDF.gedraId to formId), assertIs<FormSent.Saved>(sent).item)
    }

    @Test
    fun aFormNotInItsWorkflowIsEngagedOnceThenSaved() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val plan = planFor(engaged = false)
        val values = mapOf("budget.lines[0].item" to "Paint")
        assertIs<FormSent.Saved>(send(calls, plan, values))
        assertIs<FormSent.Saved>(send(calls, plan, values))
        val save = "save grants budget list saveBudget $formId"
        assertEquals(listOf("engage grants budget $formId", save, save), calls.log)
        // Nothing is engaged or saved while the page's own check finds a problem.
        val idle = Recorded(savedEdit)
        assertIs<FormSent.Invalid>(send(idle, planFor(engaged = false), mapOf("budget.lines[0].cost" to "5")))
        assertEquals(emptyList(), idle.log)
    }

    @Test
    fun aRefusedSaveIsShownOnTheFieldsItNamesAsThePageNumbersThem() = GlobalScope.promise {
        val calls = Recorded {
            throw ApiError(
                "Refused.", false, 400, null, null,
                mapOf(
                    EP.failures to listOf(
                        mapOf(GE.traitId to "budget", EP.failurePath to "data.lines[1].cost", EP.failureMessage to "Too much."),
                    ),
                ),
            )
        }
        // The page removed its row 1, so the data's row 1 is the page's row 2.
        val values = mapOf("budget.lines[0].item" to "Paint", "budget.lines[2].item" to "Brushes", "budget.lines[2].cost" to "900")
        val sent = assertIs<FormSent.Invalid>(send(calls, planFor(engaged = true), values))
        assertEquals(listOf("budget.lines[2].cost" to "Too much."), sent.problems.map { it.name to it.message })
        // A refusal naming no field is the page's failure to show.
        val plain = Recorded { throw ApiError("Not eligible.", false, 400, null, null) }
        assertFailsWith<ApiError> { send(plain, planFor(engaged = true), values) }
    }

    @Test
    fun rowsWithALineRemovedOrLeftBlankAreClosedUp() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val values = mapOf(
            "budget.lines[0].item" to "Paint", "budget.lines[0].cost" to "120",
            // Row 1 was removed; row 2 was added and left blank.
            "budget.lines[2].item" to "", "budget.lines[2].cost" to "",
            "budget.lines[3].item" to "Brushes", "budget.lines[3].cost" to "40",
        )
        send(calls, planFor(engaged = true), values)
        val lines = listOf(mapOf("item" to "Paint", "cost" to 120L), mapOf("item" to "Brushes", "cost" to 40L))
        assertEquals(mapOf("budget" to mapOf("lines" to lines)), calls.sent)
        // A problem in a row is shown at the row's controls as the page numbers them.
        val missing = check(planFor(engaged = true), mapOf("budget.lines[0].item" to "Paint", "budget.lines[4].cost" to "3"))
        assertEquals(listOf("budget.lines[4].item"), missing.problems.map { it.name })
        // Every row removed: the list the layout requires is missing, at the list.
        val none = check(planFor(engaged = true), mapOf("budget.lines[0].item" to ""))
        assertEquals(listOf("budget.lines"), none.problems.map { it.name })
    }

    @Test
    fun rowNumbersMapBothWaysAndNestedListsAreClosedUpToo() {
        val rows = RowIndexes.of(mapOf("t.g[1].m[3]" to "a", "t.g[1].m[5]" to "b", "t.g[4].m[0]" to "", "t.x" to "y"))
        assertEquals("t.g[0].m[1]", rows.toDense("t.g[1].m[5]"))
        assertNull(rows.toDense("t.g[4].m[0]"))
        assertEquals("t.g[1].m[5]", rows.toPage("t.g[0].m[1]"))
        assertEquals("t.x", rows.toPage("t.x"))
        // A row the page does not have keeps its number.
        assertEquals("t.g[7]", rows.toPage("t.g[7]"))
        // A lone checkbox is yes or no either way, so a row of them left unticked is kept; empty text alone is blank.
        val boxes = RowIndexes.of(mapOf("t.r[0].coming" to true, "t.r[1].coming" to false, "t.r[2].note" to "", "t.r[3].coming" to false))
        assertEquals("t.r[1].coming", boxes.toDense("t.r[1].coming"))
        assertNull(boxes.toDense("t.r[2].note"))
        assertEquals("t.r[2].coming", boxes.toDense("t.r[3].coming"))
    }

    @Test
    fun controlsAreFilledFromTheFormsData() {
        val values = controlValuesOf(
            mapOf(
                "budget" to mapOf("lines" to listOf(mapOf("item" to "Paint", "cost" to 120.0))),
                "inquiry" to mapOf("topics" to listOf("a", "c"), "agreed" to true, "kind" to "big"),
            ),
        )
        assertEquals("Paint", values["budget.lines[0].item"])
        assertEquals(listOf("a", "c"), values["inquiry.topics"])

        fun fill(kind: String, name: String, value: String = "", checked: Boolean = false) =
            filledControl(FormControl(name, kind, value, checked), values[name])
        assertEquals("120", fill("number", "budget.lines[0].cost").value)
        assertTrue(fill("checkbox", "inquiry.topics", "c").checked)
        assertFalse(fill("checkbox", "inquiry.topics", "b", checked = true).checked)
        assertTrue(fill("checkbox", "inquiry.agreed", "on").checked)
        assertTrue(fill("radio", "inquiry.kind", "big").checked)
        assertFalse(fill("radio", "inquiry.kind", "small", checked = true).checked)
        assertEquals(listOf("a", "c"), fill("select-multiple", "inquiry.topics").selected)
        // A list is no text box's value, and a button is left as it is.
        assertEquals("kept", fill("text", "inquiry.topics", "kept").value)
        assertEquals("Go", filledControl(FormControl("x.y", "submit", "Go"), "z").value)
    }

    // --- a page that does not show every field (issue #2140) ------------------------------------------------

    /**
     * A workflow's view asked against a form whose [notes] are stored (or only suggested): a trait with a number the form
     * must have, and fields a page may or may not show; [required] says whether the task requires the trait.
     */
    private fun notesPlan(notes: Map<String, Any?>?, required: Boolean = false, suggested: Boolean = false): EmbedPlan {
        val text = mapOf(SCH.type to "string")
        val type = mapOf(
            SCH.type to "object",
            SCH.properties to mapOf(
                "note" to text, "extra" to text, "urgent" to mapOf(SCH.type to "boolean"), "kind" to text + (SCH.default to "plain"),
                "topics" to mapOf(SCH.type to "array", SCH.items to text),
                "address" to mapOf(SCH.type to "object", SCH.properties to mapOf("city" to text, "zip" to text)),
                "lines" to mapOf(
                    SCH.type to "array",
                    SCH.items to mapOf(SCH.type to "object", SCH.properties to mapOf("item" to text, "cost" to text)),
                ),
                "why" to text,
            ),
            SCH.required to listOf("kind"),
            // `why` is given only when the note is urgent, though it need not be then.
            SCH.kIf to mapOf(SCH.required to listOf("urgent"), SCH.properties to mapOf("urgent" to mapOf(SCH.const to false))),
            SCH.kThen to mapOf(SCH.not to mapOf(SCH.required to listOf("why"))),
        )
        val entry = mapOf<String, Any?>(GE.traitId to "notes", GE.data to notes, GE.source to (if (suggested) GSRC.prefill else GSRC.user))
        val view = mapOf<String, Any?>(
            WVF.found to true, WFD.workflowId to "edit", WFD.entry to "coreDetails",
            SCH.dDefs to mapOf("t.Notes" to type),
            WFD.tasks to listOf(
                mapOf(
                    WFD.id to "all",
                    WFD.traits to listOf(mapOf(WFD.traitId to "notes", WFD.required to required, WVF.schemaRef to "#/\$defs/t.Notes")),
                    WFD.saves to listOf(mapOf(WFD.id to "save", WFD.kind to "edit")),
                    WVF.entries to listOfNotNull(entry.takeIf { notes != null }),
                ),
            ),
        )
        return planOf(embedViewOf(view)!!, null, null, null, formId)
    }

    private fun names(vararg fields: String): PageNames = PageNames(fields.map { "notes.$it" }.toSet())

    @Test
    fun anEditKeepsTheFieldsThePageHasNoControlFor() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val stored = mapOf<String, Any?>("note" to "old", "extra" to "kept?", "urgent" to true, "kind" to "special")
        val values = mapOf("notes.note" to "new", "notes.urgent" to true)
        assertIs<FormSent.Saved>(sendForm(calls, "c", notesPlan(stored), values, names("note", "urgent")))
        // Sent whole, with what is stored for the rest -- the required `kind` is not put back to its default -- and with the
        // fields the page has, which are all the save writes.
        assertEquals(mapOf("notes" to stored + ("note" to "new")), calls.sent)
        assertEquals(mapOf("notes" to setOf("note", "urgent")), calls.fields)
    }

    @Test
    fun aFieldTheVisitorEmptiedIsClearedThoughItsControlHoldsNothing() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val stored = mapOf("note" to "old", "topics" to listOf("a"), "kind" to "plain")
        // Every box under `topics` is unticked, so the page has no value for it, only its name.
        sendForm(calls, "c", notesPlan(stored), mapOf("notes.note" to "old"), names("note", "topics"))
        assertEquals(mapOf("notes" to mapOf("note" to "old", "kind" to "plain")), calls.sent)
        assertEquals(mapOf("notes" to setOf("note", "topics")), calls.fields)
    }

    @Test
    fun anOptionalTraitTheVisitorEmptiedIsSentAndOneBlankThroughoutIsNot() = GlobalScope.promise {
        val blank = mapOf("notes.note" to "", "notes.urgent" to false)
        val shown = names("note", "urgent")
        fun sentFor(stored: Map<String, Any?>?, plan: EmbedPlan = notesPlan(stored)) = checkPage(plan, blank, shown)
        val emptied = sentFor(mapOf("note" to "old", "extra" to "more", "kind" to "plain"))
        assertEquals(mapOf("notes" to mapOf("extra" to "more", "urgent" to false, "kind" to "plain")), emptied.entries)
        assertEquals(mapOf("notes" to setOf("note", "urgent")), emptied.fields)
        // Nothing stored, nothing stored for the fields the page shows, or only a suggestion the visitor took out.
        assertEquals(emptyMap<String, Any?>(), sentFor(null).entries)
        assertEquals(emptyMap<String, Any?>(), sentFor(mapOf("extra" to "more", "urgent" to false, "kind" to "plain")).entries)
        assertEquals(emptyMap<String, Any?>(), sentFor(null, notesPlan(mapOf("note" to "try this"), suggested = true)).entries)
        // A trait the page has no control for is not sent, though the task requires it.
        val without = checkPage(notesPlan(null, required = true), emptyMap(), PageNames(setOf("site.newsletter")))
        assertEquals(emptyMap<String, Any?>(), without.entries)
    }

    @Test
    fun aPartOfAnObjectIsThePagesAndAListIsItsWhole() {
        val address = mapOf("city" to "Oslo", "zip" to "0150")
        val stored = mapOf("address" to address, "lines" to listOf(mapOf("item" to "Paint", "cost" to "12")), "kind" to "plain")
        val values = mapOf("notes.address.city" to "Bergen", "notes.lines[0].item" to "Paint")
        val check = checkPage(notesPlan(stored), values, PageNames(values.keys))
        assertEquals(setOf("address.city", "lines"), check.fields["notes"])
        // The zip is kept; the row is what the page has of it, without the cost it has no control for.
        assertEquals(address + ("city" to "Bergen"), check.entries["notes"]!!["address"])
        assertEquals(listOf(mapOf("item" to "Paint")), check.entries["notes"]!!["lines"])
    }

    @Test
    fun rowsThePageHadAndTheVisitorRemovedAreThePagesAndADisabledControlIsNot() {
        val stored = mapOf("note" to "old", "extra" to "more", "lines" to listOf(mapOf("item" to "Paint")), "kind" to "plain")
        val loaded = setOf("notes.note", "notes.extra", "notes.lines[0].item")
        val values = mapOf("notes.note" to "old")
        // Its one row gone, and `extra` disabled since the form was loaded.
        val names = PageNames(now = setOf("notes.note"), before = loaded, disabled = setOf("notes.extra"))
        val check = checkPage(notesPlan(stored), values, names)
        assertEquals(setOf("note", "lines"), check.fields["notes"])
        assertEquals(mapOf("note" to "old", "extra" to "more", "kind" to "plain"), check.entries["notes"])
        assertEquals(loaded, names.all)
        // A button or a file input holds no field's value.
        val controls = listOf("notes.note" to "text", "notes.extra" to "file", "go" to "submit")
            .map { (name, kind) -> FormControl(name, kind, "") }
        assertEquals(setOf("notes.note"), PageNames.of(controls))
    }

    @Test
    fun aFormNotYetFilledIsNotSentSinceItsBlankControlsSayNothing() = GlobalScope.promise {
        val calls = Recorded(savedEdit)
        val plan = notesPlan(mapOf("note" to "old", "kind" to "plain"))
        assertIs<FormSent.Unfilled>(sendForm(calls, "c", plan, mapOf("notes.note" to ""), names("note"), filled = false))
        assertEquals(emptyList(), calls.log)
        // Filled, the same blank is the visitor's, and clears the note.
        assertIs<FormSent.Saved>(sendForm(calls, "c", plan, mapOf("notes.note" to ""), names("note"), filled = true))
        assertEquals(mapOf("notes" to mapOf("kind" to "plain")), calls.sent)
    }

    @Test
    fun anAnswerThatRulesOutAFieldThePageDoesNotShowDropsIt() {
        val stored = mapOf("urgent" to true, "why" to "Rain", "kind" to "plain")
        val check = checkPage(notesPlan(stored), mapOf("notes.urgent" to false), names("urgent"))
        assertEquals(emptyList(), check.problems)
        assertEquals(mapOf("notes" to mapOf("urgent" to false, "kind" to "plain")), check.entries)
        // A page that shows it is told of it there.
        val both = checkPage(notesPlan(stored), mapOf("notes.urgent" to false, "notes.why" to "Rain"), names("urgent", "why"))
        assertEquals(listOf("notes.why"), both.problems.map { it.name })
    }

    /** Issue #2139: the save answers for what it causes, and so does the page, but for a field it shows. */
    @Test
    fun anOldProblemInAFieldThePageDoesNotShowDoesNotStopItsSave() {
        // Stored before `why` was ruled out by `urgent`.
        val stored = mapOf("urgent" to false, "why" to "Rain", "kind" to "plain")
        val hidden = checkPage(notesPlan(stored), mapOf("notes.note" to "new"), names("note"))
        assertEquals(emptyList(), hidden.problems)
        assertEquals(mapOf("notes" to stored + ("note" to "new")), hidden.entries)
        val shown = checkPage(notesPlan(stored), mapOf("notes.note" to "new", "notes.why" to "Rain"), names("note", "why"))
        assertEquals(listOf("notes.why"), shown.problems.map { it.name })
    }

    private fun control(name: String, value: String = "", kind: String = "text", checked: Boolean = false, disabled: Boolean = false) =
        FormControl("notes.$name", kind, value, checked, disabled = disabled)

    @Test
    fun aDisabledRowOfAListThePageSpeaksForIsSentAsItIs() {
        val lines = listOf(mapOf("item" to "Paint", "cost" to "12"), mapOf("item" to "Tape"))
        val plan = notesPlan(mapOf("lines" to lines, "topics" to listOf("a"), "extra" to "more", "kind" to "plain"))
        val locked = listOf(
            control("lines[0].item", "Paint", disabled = true), control("lines[0].cost", "12", disabled = true),
            control("lines[1].item", "Tape", disabled = true), control("extra", "stale", disabled = true),
        )
        fun check(controls: List<FormControl>, before: Set<String> = emptySet()) =
            readPage(plan, controls, before).let { checkPage(plan, it.values, it.names) }
        val added = check(locked + control("lines[2].item", "Glue"))
        assertEquals(lines + mapOf("item" to "Glue"), added.entries["notes"]!!["lines"])
        assertEquals(mapOf("notes" to setOf("lines")), added.fields)
        assertEquals("more", added.entries["notes"]!!["extra"])
        // Every row disabled, the list is not the page's, until a row it had is removed.
        assertEquals(emptyMap(), check(locked).fields)
        val removed = check(locked.drop(2), setOf("notes.lines[0].item", "notes.lines[1].item"))
        assertEquals(lines.drop(1), removed.entries["notes"]!!["lines"])
        // A choice ticked and disabled stays with the others.
        val choices = listOf(
            control("topics", "a", "checkbox", checked = true, disabled = true),
            control("topics", "b", "checkbox", checked = true),
        )
        assertEquals(listOf("a", "b"), check(choices).entries["notes"]!!["topics"])
        // Of two controls of one name, the disabled one is a stand-in; and a form that creates one reads none.
        val twice = listOf(control("lines[0].item", "no", disabled = true), control("lines[0].item", "yes"))
        assertEquals(listOf(mapOf("item" to "yes")), check(twice).entries["notes"]!!["lines"])
        val create = EmbedPlan("w", "t", "s", plan.traits, plan.layouts, null)
        assertEquals(mapOf("notes.lines[2].item" to "Glue"), readPage(create, locked + control("lines[2].item", "Glue")).values)
    }

    @Test
    fun aValueItsControlCannotShowIsKeptUntilTheVisitorAnswers() {
        val stored = mapOf("note" to "refunds", "topics" to listOf("a", "z"), "extra" to "one\r\ntwo", "urgent" to true, "kind" to "plain")
        val plan = notesPlan(stored)
        val isList = { name: String -> isListField(plan, name) }
        // As filled: a select with no such choice, boxes for some of the choices, and a text area with its own line ends.
        val filled = listOf(
            control("note", "", "select-one"), control("topics", "a", "checkbox", checked = true), control("topics", "b", "checkbox"),
            control("extra", "one\ntwo", "textarea"), control("urgent", "on", "checkbox", checked = true), control("kind", "", "hidden"),
        )
        val unshown = unshownOf(filled, controlValuesOf(plan.stored), isList)
        assertEquals(setOf("notes.note", "notes.topics"), unshown.keys)

        fun marked(c: FormControl) = FormControl(c.name, c.kind, c.value, c.checked, unshown = unshown[c.name])
        val asFilled = filled.map(::marked)
        assertEquals(listOf("notes.note", "notes.topics"), unshownNames(asFilled, isList))
        val values = readPage(plan, asFilled).values
        assertEquals("refunds", values["notes.note"])
        assertEquals(listOf("a", "z"), values["notes.topics"])
        // Once a control holds something else, it is the visitor's answer.
        val ticked = filled.map { marked(if (it.value == "b") control("topics", "b", "checkbox", checked = true) else it) }
        assertEquals(listOf("a", "b"), readPage(plan, ticked).values["notes.topics"])
        val chosen = filled.map { marked(if (it.name == "notes.note") control("note", "billing", "select-one") else it) }
        assertEquals("billing", readPage(plan, chosen).values["notes.note"])
    }

    @Test
    fun theReportOfAFormThatEditsMissesOnlyWhatTheFormLacks() {
        // The budget's lines are required: missed by a page without them while the form has none.
        val page = listOf("budget.other")
        assertEquals(emptyList(), mismatchOf(planFor(engaged = true, lines = listOf(mapOf("item" to "Paint"))), page).missing)
        val none = viewResults(engaged = true).let { view ->
            val task = (view[WFD.tasks] as List<*>).single() as Map<*, *>
            view + (WFD.tasks to listOf(task - WVF.entries))
        }
        assertEquals(listOf("budget.lines"), mismatchOf(planOf(embedViewOf(none)!!, null, null, null, formId), page).missing)
    }
}
