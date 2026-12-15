package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.HACT
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UiAction
import com.dynamicruntime.common.uiblock.UiCall
import com.dynamicruntime.common.uiblock.UiRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Which menu item the app bar shows beside the brand (issue #2117): the first marked for it, and never another. */
class BarLinkItemTest {

    private fun item(id: String, inBar: Boolean = false, parentId: String? = null, action: UiAction? = UiRoute(id)) =
        MenuItem(id, id, action, parentId, inBar)

    @Test
    fun theMarkedItemIsTheBars() {
        assertEquals("forms", barLinkItem(listOf(item("home"), item("forms", inBar = true), item("users")))?.id)
    }

    @Test
    fun aMenuWithNoneGivesTheBarNoLink() {
        assertNull(barLinkItem(emptyList()))
        assertNull(barLinkItem(listOf(item("home"), item("users"))))
    }

    @Test
    fun onlyTheFirstOfSeveralIsShown() {
        assertEquals("forms", barLinkItem(listOf(item("home"), item("forms", inBar = true), item("reports", inBar = true)))?.id)
    }

    @Test
    fun anItemThatOpensNoPageIsPassedOver() {
        // The backend refuses both; the bar draws a link to a page or nothing.
        val logout = item(HMENU.logout, inBar = true, action = UiCall(HACT.logout))
        val header = item("work", inBar = true, action = null)
        assertEquals("forms", barLinkItem(listOf(logout, header, item("forms", inBar = true)))?.id)
    }

    @Test
    fun anItemOfAGroupMayBeTheBarsWhileTheMenuDrawsIt() {
        val audits = item("audits", inBar = true, parentId = "work")
        assertEquals("audits", barLinkItem(listOf(item("work", action = null), audits))?.id)
        // Its group hidden, the menu does not draw it, and so neither does the bar.
        assertNull(barLinkItem(listOf(item("home"), audits)))
    }
}
