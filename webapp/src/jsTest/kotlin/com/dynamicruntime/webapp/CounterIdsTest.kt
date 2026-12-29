package com.dynamicruntime.webapp

import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SchLayoutMode
import com.dynamicruntime.common.schema.parseSchLayout
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a create page asks a counter for, and where an issued id lands (issue #1849). */
class CounterIdsTest {
    private val receipt: SchType = parseSchemaTypes(
        mapOf(
            "c.Receipt" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "number" to mapOf(SCH.type to SCT.string, SCH.description to "The id.", SCH.counter to "receipt"),
                    "note" to mapOf(SCH.type to SCT.string, SCH.description to "A note."),
                ),
            ),
        ),
    ).getValue("c.Receipt")

    private val form = FormOpts(friendly = true)

    @Test
    fun aFieldWithNoIdIsAskedForOnceATrait() {
        val traits = listOf("receipt" to receipt, "receipt" to receipt)
        assertEquals(listOf(CounterSlot("receipt", "number", "receipt")), counterSlotsToFill(traits, form) { emptyMap() })
        // One that holds an id already, or a trait the page has no values for, asks nothing.
        assertTrue(counterSlotsToFill(traits, form) { mapOf("number" to "R-0001") }.isEmpty())
        assertTrue(counterSlotsToFill(traits, form) { null }.isEmpty())
    }

    @Test
    fun eachEntryOfATraitIsGivenItsOwnId() {
        val entries = listOf(
            mapOf(GE.traitId to "receipt", GE.data to mapOf("note" to "a")),
            mapOf(GE.traitId to "receipt", GE.data to mapOf("number" to "R-0001")),
            mapOf(GE.traitId to "receipt", GE.data to emptyMap<String, Any?>()),
            mapOf(GE.traitId to "other", GE.data to emptyMap<String, Any?>()),
        )
        val slots = counterSlotsInEntries(entries, form) { if (it == "receipt") receipt else null }
        assertEquals(2, slots.size)
        // Filled in order: each id to the first entry of its trait still without one.
        val once = withCounterId(entries, slots[0], "R-0002")
        val twice = withCounterId(once, slots[1], "R-0003")
        assertEquals(listOf("R-0002", "R-0001", "R-0003", null), twice.map { (it[GE.data] as Map<*, *>)["number"] })
        assertEquals("a", (twice[0][GE.data] as Map<*, *>)["note"])
        // With every entry given one, a late id goes nowhere.
        assertEquals(twice, withCounterId(twice, slots[0], "R-0004"))
    }

    private val ticket: SchType = parseSchemaTypes(
        mapOf(
            "c.Ticket" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "ticketNo" to mapOf(SCH.type to SCT.string, SCH.description to "The id.", SCH.counter to "ticket"),
                    "stamp" to mapOf(SCH.type to SCT.string, SCH.description to "Computed.", SCH.derived to true),
                ),
            ),
        ),
    ).getValue("c.Ticket")

    /** A counter that gives its ids at save (issue #1852) is asked nothing as a form opens, and only at an edit's Save. */
    @Test
    fun aCounterGivingItsIdsAtSaveIsLeftToTheServer() {
        val onSave = countersOnSaveOf(
            mapOf("ticket" to mapOf(CTR.issue to CTR.issueOnSave), "receipt" to mapOf(CTR.issue to CTR.issueOnOpen)),
        )
        assertEquals(setOf("ticket"), onSave)
        assertTrue(countersOnSaveOf(null).isEmpty())
        val traits = listOf("receipt" to receipt, "ticket" to ticket)
        val opts = FormOpts(friendly = true, countersOnSave = onSave)
        assertEquals(listOf("receipt"), counterSlotsToFill(traits, opts) { emptyMap() }.map { it.counterId })
        val entries = listOf(mapOf(GE.traitId to "ticket", GE.data to emptyMap<String, Any?>()))
        assertTrue(counterSlotsInEntries(entries, opts) { ticket }.isEmpty())
    }

    /** A section whose only field such a counter fills is not drawn until it holds the id; a derived field does not count. */
    @Test
    fun aSectionWithNothingButAnIdGivenAtSaveIsHidden() {
        val opts = FormOpts(friendly = true, countersOnSave = setOf("ticket", "receipt"))
        assertTrue(hiddenUntilSaved(ticket, emptyMap(), opts))
        assertTrue(!hiddenUntilSaved(ticket, mapOf("ticketNo" to "TK-001"), opts))
        assertTrue(!hiddenUntilSaved(ticket, emptyMap(), FormOpts(friendly = true)))
        // A section with a field of its own to fill is drawn, its id field left off.
        assertTrue(!hiddenUntilSaved(receipt, emptyMap(), opts))
        assertEquals(setOf("number"), fieldsGivenAtSave(receipt, emptyMap(), opts))
    }

    /** A receipt whose `refundNo` is given to a refund only, and whose `auditNo` only an administrator is shown. */
    private fun refundType(kind: Map<String, Any?>): SchType = parseSchemaTypes(
        mapOf(
            "c.Refund" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    "kind" to mapOf(SCH.type to SCT.string) + kind,
                    "refundNo" to mapOf(SCH.type to SCT.string, SCH.counter to "refund"),
                    "auditNo" to mapOf(SCH.type to SCT.string, SCH.counter to "refund", SCH.visibleWhen to "kdr:hasAdminLevel"),
                ),
                SCH.kIf to mapOf(SCH.required to listOf("kind"), SCH.properties to mapOf("kind" to mapOf(SCH.const to "refund"))),
                SCH.kThen to mapOf(SCH.required to listOf("refundNo")),
                SCH.kElse to mapOf(SCH.not to mapOf(SCH.required to listOf("refundNo"))),
            ),
        ),
    ).getValue("c.Refund")

    private val refund: SchType = refundType(emptyMap())

    /** A field the form does not show for another reason is given no id: the save would be refused it. */
    @Test
    fun aFieldTheFormDoesNotOfferIsGivenNoId() {
        val opts = FormOpts(friendly = true, gateAllows = { false }, countersOnSave = setOf("refund"))
        assertEquals(setOf("refundNo"), fieldsGivenAtSave(refund, mapOf("kind" to "refund"), opts))
        assertTrue(fieldsGivenAtSave(refund, mapOf("kind" to "sale"), opts).isEmpty())
        // A layout that chooses its fields and leaves this one out.
        val layout = parseSchLayout(
            "Refund", mapOf(SL.mode to SchLayoutMode.authoritative.name, SL.schemaFields to listOf(mapOf(SL.field to "kind"))),
        )
        val laidOut = FormOpts(friendly = true, fieldLayouts = mapOf("c.Refund" to layout), countersOnSave = setOf("refund"))
        assertTrue(fieldsGivenAtSave(refund, mapOf("kind" to "refund"), laidOut).isEmpty())
        // The client's check asks nothing for a field about to be given its id.
        assertTrue(checkFormInput(refund, mapOf("kind" to "refund"), emptyMap()).isValid)
    }

    /** A counter is asked for an id only where the form draws its field (issue #2112). */
    @Test
    fun anIdIsAskedForOnlyWhereTheFormDrawsItsField() {
        fun asked(type: SchType, values: Map<String, Any?>, opts: FormOpts) =
            counterSlotsToFill(listOf("refund" to type), opts) { values }.map { it.field }
        val person = FormOpts(friendly = true, gateAllows = { false })
        assertEquals(emptyList(), asked(refund, emptyMap(), person))
        assertEquals(emptyList(), asked(refund, mapOf("kind" to "sale"), person))
        assertEquals(listOf("refundNo"), asked(refund, mapOf("kind" to "refund"), person))
        // What the viewer is not offered is asked for only where it is, and what the layout leaves out, never.
        assertEquals(listOf("auditNo"), asked(refund, mapOf("kind" to "sale"), form))
        val layout = parseSchLayout(
            "Refund", mapOf(SL.mode to SchLayoutMode.authoritative.name, SL.schemaFields to listOf(mapOf(SL.field to "kind"))),
        )
        val laidOut = FormOpts(friendly = true, fieldLayouts = mapOf("c.Refund" to layout))
        assertEquals(emptyList(), asked(refund, mapOf("kind" to "refund"), laidOut))
        // Left alone, an answer with a default is its default (issue #2087).
        assertEquals(listOf("refundNo"), asked(refundType(mapOf(SCH.default to "refund")), emptyMap(), person))
        assertEquals(emptyList(), asked(refundType(mapOf(SCH.default to "sale")), emptyMap(), person))
    }

    /** An id goes to the entry that asks for one, past one of the same trait that may not have it. */
    @Test
    fun anIdGoesToTheEntryThatAsksForIt() {
        val person = FormOpts(friendly = true, gateAllows = { false })
        fun entry(kind: String) = mapOf(GE.traitId to "refund", GE.data to mapOf("kind" to kind))
        val entries = listOf(entry("sale"), entry("refund"))
        val slot = counterSlotsInEntries(entries, person) { refund }.single()
        val filled = withCounterId(entries, slot, "RF-1") { _, data -> wantsId(refund, data, slot.field, person) }
        assertEquals(listOf(null, "RF-1"), filled.map { (it[GE.data] as Map<*, *>)["refundNo"] })
        // With the answer changed while it was on its way, it goes nowhere.
        val changed = listOf(entry("sale"), entry("sale"))
        assertEquals(changed, withCounterId(changed, slot, "RF-1") { _, data -> wantsId(refund, data, slot.field, person) })
    }

    /** An id taken off a form is put back where it was, and no other is asked for. */
    @Test
    fun anIdOnceIssuedIsKeptForItsField() {
        val slot = CounterSlot("refund", "refundNo", "refund")
        val other = CounterSlot("other", "refundNo", "refund")
        val kept = listOf(KeptId(slot, "RF-1", "t1"), KeptId(slot, "RF-2", "t2"))
        fun given(slots: List<CounterSlot>, inUse: Set<String> = emptySet(), client: String? = null) =
            keptIdsFor(slots, kept, inUse, client).map { it?.value }
        assertEquals(listOf<String?>("RF-1"), given(listOf(slot)))
        // Two entries of a trait, each its own; one another entry shows, and one for another field or client, is not it.
        assertEquals(listOf("RF-1", "RF-2", null), given(listOf(slot, slot, slot)))
        assertEquals(listOf<String?>("RF-2"), given(listOf(slot), inUse = setOf("RF-1")))
        assertEquals(listOf<String?>(null), given(listOf(other)))
        assertEquals(listOf<String?>(null), given(listOf(slot), client = "acme"))
        // The one a form stores comes first, as it never changes, and is sent with no token.
        val stored = storedIds(listOf(slot, other), mapOf("refund" to mapOf("refundNo" to "RF-0"), "other" to mapOf("refundNo" to "")))
        assertEquals(listOf("RF-0"), stored.map { it.value })
        assertEquals("RF-0", keptIdsFor(listOf(slot), stored + kept).single()?.value)
        assertEquals(listOf("t1", "t2"), keptWith(stored + kept, kept).mapNotNull { it.token })
    }

    /** A counter that fails takes no other's id with it: each is kept as it is issued, and not asked for again. */
    @OptIn(DelicateCoroutinesApi::class)
    @Test
    fun anIdIsKeptThoughALaterCounterFails() = GlobalScope.promise {
        val slots = listOf(CounterSlot("refund", "refundNo", "refund"), CounterSlot("ticket", "ticketNo", "ticket"))
        var kept = emptyList<KeptId>()
        val asked = mutableListOf<String>()
        var failing = true
        suspend fun ask() = idsFor(
            slots, kept,
            issue = { counterId, _ ->
                asked.add(counterId)
                if (failing && counterId == "ticket") throw IllegalStateException("No such counter.")
                IssuedId("$counterId-${asked.size}", "t${asked.size}")
            },
        ) { kept = keptWith(kept, listOf(it)) }
        assertTrue(runCatching { ask() }.isFailure)
        assertEquals(listOf("refund-1"), kept.map { it.value })
        failing = false
        assertEquals(listOf("refund-1", "ticket-3"), ask().map { it.value })
        assertEquals(listOf("refund", "ticket", "ticket"), asked)
    }

    /** The ids such counters gave a stored form, which the listing names. */
    @Test
    fun theIdsGivenAtSaveAreReadOffTheStoredForm() {
        val stored = listOf(
            mapOf(GE.traitId to "receipt", GE.data to mapOf("number" to "R-0001")),
            mapOf(GE.traitId to "ticket", GE.data to mapOf("ticketNo" to "TK-001")),
        )
        val types = mapOf("receipt" to receipt, "ticket" to ticket)
        assertEquals(listOf("TK-001"), idsGivenAtSave(stored, setOf("ticket")) { types[it] })
        assertTrue(idsGivenAtSave(stored, emptySet()) { types[it] }.isEmpty())
    }

    @Test
    fun aSaveSendsTheTokensItWasGiven() {
        val body = workflowSaveBody("create", "first", "save", emptyList(), counterTokens = listOf("t1"))
        assertEquals(listOf("t1"), body[CTR.counterTokens])
        assertTrue(CTR.counterTokens !in workflowSaveBody("create", "first", "save", emptyList()))
    }
}
