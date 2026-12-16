package com.dynamicruntime.embed

import com.dynamicruntime.common.user.AEP
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/** Signing a visitor in (issue #2120) when a request fails part way: the page may repeat the call with the same code. */
@OptIn(DelicateCoroutinesApi::class)
class EmbedSignInTest {
    /** Runs [block] with the browser's `fetch` answering by path; asking who is signed in fails the first time of each call. */
    private suspend fun withSelfInfoFailingOnce(block: suspend (asked: MutableList<String>, failNext: () -> Unit) -> Unit) {
        val scope: dynamic = js("globalThis")
        val oldFetch = scope.fetch
        val oldWindow = scope.window
        val asked = mutableListOf<String>()
        var failing = false
        scope.window = js("({})")
        scope.fetch = { url: String, _: dynamic ->
            asked.add(url)
            if (failing && url.endsWith(AEP.selfInfo)) {
                failing = false
                Promise.reject(Throwable("The connection dropped."))
            } else {
                val body = """{"results": {"formAuthToken": "t", "userId": 7, "authId": "a"}}"""
                val response: dynamic = js("({ok: true, status: 200, headers: {get: function() { return null; }}})")
                response.text = { Promise.resolve(body) }
                Promise.resolve(response)
            }
        }
        try {
            block(asked) { failing = true }
        } finally {
            scope.fetch = oldFetch
            scope.window = oldWindow
        }
    }

    @Test
    fun aCallThatFailsOnlyAtItsLastRequestMayBeRepeatedWithTheSameCode() = GlobalScope.promise {
        withSelfInfoFailingOnce { asked, failNext ->
            val calls = listOf<Pair<suspend (String) -> Unit, suspend (String) -> Any?>>(
                Pair({ EmbedApi.sendCode(it) }, { EmbedApi.signInOrRegister(it, "CODE", null) }),
                Pair({ EmbedApi.sendCode(it) }, { EmbedApi.register(it, "CODE", null) }),
                Pair({ EmbedApi.sendSignInCode(it) }, { EmbedApi.signIn(it, "CODE") }),
            )
            for ((i, call) in calls.withIndex()) {
                val (send, enter) = call
                val address = "pat$i@example.com"
                send(address)
                failNext()
                assertFails { enter(address) }
                assertEquals(1, asked.count { it.endsWith(AEP.selfInfo) })
                // The same code again: the token is still held, so the page is not told that no code was sent.
                enter(address)
                // Signed in, the code is done with.
                assertFailsWith<IllegalStateException> { enter(address) }
                asked.clear()
            }
        }
    }
}
