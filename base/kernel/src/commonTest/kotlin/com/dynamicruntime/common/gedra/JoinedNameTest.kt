package com.dynamicruntime.common.gedra

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a join role adds to a person's name, and taking it off again (issue #2125). */
class JoinedNameTest {
    @Test
    fun aRolesSuffixGoesAfterThePersonsName() {
        assertEquals("Pat (Reviewer)", joinedName(" Pat ", "Reviewer"))
        assertEquals("Pat", joinedName(" Pat ", ""))
        // A suffix alone names nobody.
        assertNull(joinedName(" ", "Reviewer"))
        assertNull(joinedName(null, "Reviewer"))
    }

    @Test
    fun thePersonsOwnNameIsTheNameWithoutTheRolesSuffix() {
        assertEquals("Pat", ownNameOf(joinedName("Pat", "Reviewer"), "Reviewer"))
        // Only the suffix the role added: another in the name is the person's.
        assertEquals("Pat (Reviewer)", ownNameOf("Pat (Reviewer)", "Committee"))
        assertEquals("Pat (Reviewer)", ownNameOf("Pat (Reviewer)", ""))
        assertNull(ownNameOf(null, "Reviewer"))
    }
}
