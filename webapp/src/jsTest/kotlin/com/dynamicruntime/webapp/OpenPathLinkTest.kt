package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.HACT
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UiCall
import com.dynamicruntime.common.uiblock.UiRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Pure-logic coverage for [openPathHref] (issue #2109): which menu items link out of the app, and to where. */
class OpenPathLinkTest {
    private fun openPath(path: String) = UiCall(HACT.openPath, listOf(path))

    @Test
    fun anOpenPathItemLinksToItsPath() {
        assertEquals("/cp/", openPathHref(openPath("/cp/")))
        assertEquals("/ec/login?next=%2Few", openPathHref(openPath("/ec/login?next=%2Few")))
    }

    @Test
    fun aRefusedPathMakesNoLink() {
        assertNull(openPathHref(openPath("//evil.example.com")))
        assertNull(openPathHref(openPath("https://evil.example.com/")))
        assertNull(openPathHref(openPath("javascript:alert(1)")))
        assertNull(openPathHref(openPath("")))
    }

    @Test
    fun otherActionsAreNotLinksOut() {
        assertNull(openPathHref(UiCall(HACT.logout)))
        assertNull(openPathHref(UiCall(HACT.setEnvDebug, listOf("true"))))
        assertNull(openPathHref(UiRoute(HMENU.pageForms)))
        assertNull(openPathHref(null))
    }
}
