package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.GKEYS
import com.dynamicruntime.common.home.GRIDG
import com.dynamicruntime.common.home.PFRAG
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The data grid's keyboard guide (issue #1989): the platform's key names, and the sections drawn from its copy. */
class GridGuideTest {
    private fun copy(vararg entries: Pair<String, String>): Copy = Copy(mapOf(PFRAG.gridGuideNs to mapOf(*entries)))

    @Test
    fun applesPlatformsAreToldApart() {
        assertTrue(isApplePlatform("MacIntel"))
        assertTrue(isApplePlatform("macOS"))
        assertTrue(isApplePlatform("iPad"))
        assertTrue(isApplePlatform("iPhone"))
        assertFalse(isApplePlatform("Win32"))
        assertFalse(isApplePlatform("Windows"))
        assertFalse(isApplePlatform("Linux x86_64"))
        assertFalse(isApplePlatform(null))
    }

    @Test
    fun theKeysAreNamedForThePlatform() {
        val text = copy(GRIDG.copy to "${'$'}{keys.ctrl}D fills down; ${'$'}{keys.ctrlShift}Z redoes; ${'$'}{keys.enter} edits.")
        assertEquals(listOf("Ctrl+D fills down; Ctrl+Shift+Z redoes; Enter edits."), gridGuideSections(text, mac = false))
        assertEquals("⌘D fills down; ⌘⇧Z redoes; Return edits.", gridGuideSections(text, mac = true).first())
        // Home, End, and the page keys: a Mac laptop's are Fn and an arrow.
        val move = copy(GRIDG.move to "${'$'}{keys.ctrl}${'$'}{keys.home}, ${'$'}{keys.end}, ${'$'}{keys.pageUp}, ${'$'}{keys.pageDown}")
        assertEquals("Ctrl+Home, End, Page Up, Page Down", gridGuideSections(move, mac = false).first())
        assertEquals("⌘Fn+←, Fn+→, Fn+↑, Fn+↓", gridGuideSections(move, mac = true).first())
        // Alt before an arrow that moves rows (issue #1962): a Mac's Option.
        val rows = copy(GRIDG.rows to "${'$'}{keys.alt}↑ moves up.")
        assertEquals("Alt+↑ moves up.", gridGuideSections(rows, mac = false).first())
        assertEquals("⌥↑ moves up.", gridGuideSections(rows, mac = true).first())
        // Every name the kernel lists is supplied, on both, so the backend's check of the shipped copy holds for the browser.
        for (names in listOf(GridKeyNames.mac, GridKeyNames.other)) {
            @Suppress("UNCHECKED_CAST")
            val supplied = names.data()[GKEYS.keys] as Map<String, Any?>
            assertEquals(GKEYS.names.toSet(), supplied.keys)
        }
    }

    @Test
    fun theLinksWordsAreTheAppsWhereTheCopyLeavesThemEmpty() {
        assertEquals("Keys", gridGuideLinkWords(copy(GRIDG.link to "Keys"), GRIDG.link, "Keyboard and shortcuts"))
        assertEquals("Keyboard and shortcuts", gridGuideLinkWords(copy(GRIDG.link to "  "), GRIDG.link, "Keyboard and shortcuts"))
        assertEquals("Hide shortcuts", gridGuideLinkWords(Copy.empty, GRIDG.hide, "Hide shortcuts"))
    }

    @Test
    fun theGroupsAreDrawnInOrderAnEmptyOneLeftOutAndTheOptionNoteOnAMacOnly() {
        val guide = copy(
            GRIDG.undo to "Undo.",
            GRIDG.move to "Move.",
            GRIDG.rows to "  ",
            GRIDG.macOption to "Option types.",
            GRIDG.link to "Keys",
        )
        assertEquals(listOf("Move.", "Undo."), gridGuideSections(guide, mac = false))
        assertEquals(listOf("Move.", "Undo.", "Option types."), gridGuideSections(guide, mac = true))
        // No copy -- not arrived, or every group emptied -- and there is nothing to offer: the grid draws no link.
        assertEquals(emptyList(), gridGuideSections(Copy.empty, mac = true))
        assertEquals(emptyList(), gridGuideSections(copy(GRIDG.macOption to "Option types.", GRIDG.link to "Keys"), mac = false))
    }

    @Test
    fun aGroupWhoseTemplateCannotBeEvaluatedIsLeftOutRatherThanFailingTheGrid() {
        val guide = copy(GRIDG.move to "Press ${'$'}{keys.meta}D.", GRIDG.edit to "Edit.")
        assertEquals(listOf("Edit."), gridGuideSections(guide, mac = false))
    }
}
