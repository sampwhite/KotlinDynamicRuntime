package com.dynamicruntime.common.user

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which addresses reach the same mailbox (issue #2044): the address, and a `+` form of it, which most mail services
 * deliver to the same person -- what a self-serve client's administrator held to their own mailbox may still have
 * the site mail.
 */
class SameMailboxTest {
    @Test
    fun anAddressAndItsPlusFormsAreOneMailboxAndNothingElseIs() {
        assertTrue(isSameMailbox("ada@example.com", "ada@example.com"))
        assertTrue(isSameMailbox("ada@example.com", "Ada+Pilot@Example.com"))
        // Either side may carry the +.
        assertTrue(isSameMailbox("ada+work@example.com", "ada+pilot@example.com"))
        // Another person, another domain, or no address at all is not.
        assertFalse(isSameMailbox("ada@example.com", "adam@example.com"))
        assertFalse(isSameMailbox("ada@example.com", "ada@example.org"))
        assertFalse(isSameMailbox("ada@example.com", "ada"))
        assertFalse(isSameMailbox("", "ada@example.com"))
    }
}
