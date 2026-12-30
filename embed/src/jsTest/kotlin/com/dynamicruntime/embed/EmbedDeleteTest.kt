package com.dynamicruntime.embed

import com.dynamicruntime.webapp.ApiError
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Deleting a visitor's form (issue #2199): what is asked of the server, and what a page is told when it is refused. */
@OptIn(DelicateCoroutinesApi::class)
class EmbedDeleteTest {
    /** Runs [block] with the browser's `fetch` answering [status] and [body]; `asked` has each request's method and address. */
    private suspend fun withAnswer(status: Int, body: String, block: suspend (asked: List<String>) -> Unit) {
        val scope: dynamic = js("globalThis")
        val oldFetch = scope.fetch
        val oldWindow = scope.window
        val asked = mutableListOf<String>()
        scope.window = js("({})")
        scope.fetch = { url: String, options: dynamic ->
            asked.add("${options.method} $url" + (if (options.body == undefined) "" else " with a body"))
            val response: dynamic = js("({headers: {get: function() { return null; }}})")
            response.ok = status == 200
            response.status = status
            response.text = { Promise.resolve(body) }
            Promise.resolve(response.unsafeCast<Any>())
        }
        try {
            block(asked)
        } finally {
            scope.fetch = oldFetch
            scope.window = oldWindow
        }
    }

    @Test
    fun aFormIsDeletedByItsIdAndNamedOnceGone() = GlobalScope.promise {
        withAnswer(200, """{"results": {"gedraId": "gd.fd.acme.u1"}}""") { asked ->
            assertEquals(mapOf<String, Any?>("id" to "gd.fd.acme.u1"), EmbedApi.deleteForm("acme", "gd.fd.acme.u1"))
            assertEquals(listOf("DELETE /kda/gedra/acme/formDoc?gedraId=gd.fd.acme.u1"), asked)
        }
    }

    @Test
    fun aRefusalHasTheServersStatusAndWords() = GlobalScope.promise {
        for ((status, words) in listOf(404 to "No form document 'x'.", 403 to "A sent application is kept.")) {
            withAnswer(status, """{"status": $status, "errorMessage": "$words"}""") {
                val error = EmbedJs.errorOf(assertFailsWith<ApiError> { EmbedApi.deleteForm("acme", "x") })
                assertEquals(status, error.status as Int)
                assertEquals(words, error.message as String)
            }
        }
    }
}
