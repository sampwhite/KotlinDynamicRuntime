package com.dynamicruntime.embed

import com.dynamicruntime.webapp.ApiError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The boundary between the embed's Kotlin and a site's JavaScript (issue #1977): plain values both ways, and errors. */
class EmbedJsTest {
    @Test
    fun kotlinValuesReachASiteAsPlainJavaScript() {
        val plain = EmbedJs.toPlain(mapOf("client" to "acme", "userId" to 42L, "roles" to listOf("user", "admin"), "none" to null))
        // Plain objects and arrays, which a site's code reads as any other.
        assertTrue(js("Array.isArray(plain.roles)") as Boolean)
        assertEquals("acme", plain.client as String)
        assertEquals("admin", (plain.roles as Array<dynamic>)[1] as String)
        // A Long arrives as a number, not a BigInt.
        assertEquals("number", jsTypeOf(plain.userId))
        assertEquals(42.0, plain.userId as Double)
        assertNull(plain.none)
    }

    @Test
    fun aSitesValuesReachKotlinAsMapsAndLists() {
        val request: dynamic = js("({ client: 'acme', traits: { inquiry: { useCase: 'Grants', tags: ['a', 'b'] } }, missing: undefined })")
        val options = EmbedJs.optionsOf(request)
        assertEquals("acme", options["client"])
        assertEquals(mapOf("inquiry" to mapOf("useCase" to "Grants", "tags" to listOf("a", "b"))), options["traits"])
        assertNull(options["missing"])
        // Options left out, or not an object, are none.
        assertEquals(emptyMap(), EmbedJs.optionsOf(undefined))
        assertEquals(emptyMap(), EmbedJs.optionsOf("text"))
    }

    @Test
    fun aFailureRejectsWithAnErrorASiteCanTellApart() {
        val refused = EmbedJs.errorOf(ApiError("That code is not right.", false, 400, "badInput", "t-1"))
        assertTrue(js("refused instanceof Error") as Boolean)
        assertEquals("That code is not right.", refused.message as String)
        assertEquals(400, refused.status as Int)
        assertEquals("badInput", refused.errorCode as String)
        assertEquals("t-1", refused.traceId as String)
        // Anything else has its message, and no status.
        val other = EmbedJs.errorOf(IllegalStateException("No code has been sent to pat@example.com yet."))
        assertEquals("No code has been sent to pat@example.com yet.", other.message as String)
        assertEquals(undefined, other.status)
    }
}
