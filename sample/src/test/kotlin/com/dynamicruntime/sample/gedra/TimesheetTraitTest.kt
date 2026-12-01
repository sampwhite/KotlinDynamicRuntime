package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.jsonMap
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.sample.SampleTestInstances
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The sample's list edited as a grid (issue #1953), `sample:timesheet`: a timesheet's days are a list of objects in the
 * form's own data -- no file -- validated with the rest of the form, and its totals stored from them on each save by
 * `summarizeTable`, which reads a list as it reads a table.
 *
 * Theme: #DTABL.
 */
class TimesheetTraitTest : StringSpec({
    val cxt = SampleTestInstances.default("timesheet")
    val user = TestUser.create(cxt, "hours@globex.test", userClient = SC.globex)

    fun create(days: List<Map<String, Any?>>): Map<String, Any?> {
        val entry = mapOf(GE.traitId to ST.timesheet, GE.data to mapOf(ST.days to days))
        val body = mapOf(GDF.entries to listOf(entry))
        val sent = user.client.sendEditRequest(clientPath(GEP.formDocCreate, SC.globex), null, body, HttpMethod.POST)
        return sent.rptResponseData?.jsonMap().shouldNotBeNull()
    }

    fun stored(formId: String): Map<String, Any?> {
        val entries = user.getItem(clientPath(GEP.formDoc, SC.globex), mapOf(GDF.gedraId to formId))[GDF.entries].toJsonListOfMaps()
        return entries.single { it[GE.traitId] == ST.timesheet }[GE.data].toJsonMapOrEmpty()
    }

    "a timesheet's days are saved as its own data, and its totals stored from them" {
        val days = listOf(
            mapOf(
                ST.workedOn to "2026-11-02", ST.task to "design", ST.hours to 7.5, ST.billable to true,
                ST.startedAt to "2026-11-02T15:00:00Z",
            ),
            // A moment (issue #1958): the earliest start is a moment's least, stored as one.
            mapOf(ST.workedOn to "2026-11-04", ST.task to "review", ST.hours to 2L, ST.startedAt to "2026-11-02T14:30:00Z"),
            // Sent as a form sends text: coerced as any field is.
            mapOf(ST.workedOn to "2026-11-03", ST.task to "build", ST.hours to "6"),
        )
        val created = create(days)
        created[EP.status] shouldBe null
        val formId = created[EP.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr().shouldNotBeNull()
        val data = stored(formId)
        data[ST.days].toJsonListOfMaps().map { it[ST.hours] } shouldBe listOf(7.5, 2L, 6L)
        data.filterKeys { it != ST.days } shouldBe
            mapOf(
                ST.dayCount to 3L, ST.totalHours to 15.5, ST.lastWorkedOn to "2026-11-04",
                ST.firstStartedAt to "2026-11-02T14:30:00.000Z",
            )
    }

    "a day the list's item type refuses refuses the save, named by its place in the list" {
        val refused = create(listOf(mapOf(ST.workedOn to "2026-11-02", ST.task to "design", ST.hours to 30)))
        refused[EP.status] shouldBe EXC.badInput.toLong()
        refused[EP.errorMessage].toOptStr().shouldNotBeNull() shouldContain "${ST.days}[0].${ST.hours}"
    }

    "an empty timesheet stores a count of none, and no total" {
        val created = create(emptyList())
        created[EP.status] shouldBe null
        val formId = created[EP.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr().shouldNotBeNull()
        stored(formId).filterKeys { it != ST.days } shouldBe mapOf(ST.dayCount to 0L)
    }
})
