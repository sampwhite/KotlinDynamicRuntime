package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.datafile.DFILE
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.http.request.RequestHandler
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
 * The sample's computed column (issue #1952), `sample:quote`: a quote's items are a CSV table whose amounts are worked
 * out from each item's quantity and unit price -- by every read, never trusted from the file -- and the quote's total is
 * stored from them on each save.
 *
 * Theme: #DTABL.
 */
class QuoteTraitTest : StringSpec({
    val cxt = SampleTestInstances.default("quote")
    val user = TestUser.create(cxt, "quotes@globex.test", userClient = SC.globex)

    fun envelope(handler: RequestHandler): Map<String, Any?> = handler.rptResponseData?.jsonMap().shouldNotBeNull()

    fun upload(name: String, text: String): String {
        val args = mapOf(DFILE.name to name, DFILE.mimeType to "text/csv")
        val sent = envelope(user.client.sendRawBodyRequest(DFILE.uploadPath, args, text.encodeToByteArray()))
        sent[EP.status] shouldBe null
        return sent[EP.results].toJsonMapOrEmpty()[DFILE.fileId].toOptStr().shouldNotBeNull()
    }

    fun create(items: String): Map<String, Any?> {
        val entry = mapOf(GE.traitId to ST.quote, GE.data to mapOf(ST.items to items))
        val body = mapOf(GDF.entries to listOf(entry))
        return envelope(user.client.sendEditRequest(clientPath(GEP.formDocCreate, SC.globex), null, body, HttpMethod.POST))
    }

    fun stored(formId: String): Map<String, Any?> {
        val entries = user.getItem(clientPath(GEP.formDoc, SC.globex), mapOf(GDF.gedraId to formId))[GDF.entries].toJsonListOfMaps()
        return entries.single { it[GE.traitId] == ST.quote }[GE.data].toJsonMapOrEmpty()
    }

    "a quote's amounts are worked out from its items, whatever the file says, and its total stored from them" {
        // The file's amounts are wrong, and one is missing: every amount is worked out again.
        val items = upload(
            "quote.csv",
            "description,quantity,unitPrice,amount\r\n" +
                "Paper,3,1.10,999\r\n" +
                "Pens,12,0.25,\r\n" +
                "Delivery,,15,15\r\n",
        )
        val created = create(items)
        created[EP.status] shouldBe null
        val formId = created[EP.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr().shouldNotBeNull()
        // 3.3 + 3 -- the delivery has no quantity, so no amount, which is no problem.
        stored(formId).filterKeys { it != ST.items } shouldBe mapOf(ST.itemCount to 3L, ST.totalAmount to 6.3)
    }

    "a file's computed cells are never read, so what they hold refuses nothing" {
        val items = upload("junk.csv", "description,quantity,unitPrice,amount\r\nPaper,2,1.5,not a number\r\n")
        val created = create(items)
        created[EP.status] shouldBe null
        val formId = created[EP.item].toJsonMapOrEmpty()[GDF.gedraId].toOptStr().shouldNotBeNull()
        stored(formId)[ST.totalAmount] shouldBe 3L
        // An input's own rules still hold: a unit price below zero is refused by row and column.
        val refused = create(upload("bad.csv", "description,quantity,unitPrice\r\nRefund,2,-5\r\n"))
        refused[EP.status] shouldBe EXC.badInput.toLong()
        refused[EP.errorMessage].toOptStr().shouldNotBeNull() shouldContain "Row 1, Unit price"
    }
})
