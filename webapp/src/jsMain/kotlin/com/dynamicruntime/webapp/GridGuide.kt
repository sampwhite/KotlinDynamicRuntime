package com.dynamicruntime.webapp

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.home.PFRAG
import com.dynamicruntime.common.util.evalTemplate
import kotlinx.browser.window
import react.ChildrenBuilder
import react.Key
import react.dom.html.ReactHTML.button
import react.dom.html.ReactHTML.div
import web.cssom.ClassName
import web.dom.ElementId

/**
 * The data grid's **keyboard and shortcuts guide** (issue #1989): a link in the grid's bar that opens, under the grid, what
 * its keys and buttons do -- moving and selecting, editing, rows, copy, paste and fill, undo -- and how to duplicate a
 * row. The grid does what a spreadsheet does, but only someone who already knows a spreadsheet's keys could find it.
 *
 * Its words are copy, the `grid` page file's `guide` namespace ([PFRAG.grid], [GRIDG]), so a client can reword a group
 * or empty it to leave it out; with every group empty, no link is drawn. The keys are named for the platform the person
 * is on ([GridKeyNames]): a Mac's ⌘ and Return, or Ctrl and Enter, through the template data `keys` (`${keys.ctrl}D`).
 *
 * Theme: #DTABL.
 */

/** The `grid` file's guide namespace and its keys (issue #1989). Each name matches its value. */
@Suppress("ConstPropertyName")
object GRIDG {
    const val ns = PFRAG.gridGuideNs

    /** The link's words, closed and open. */
    const val link = "link"
    const val hide = "hide"

    /** The guide's groups, in the order drawn. */
    const val move = "move"
    const val edit = "edit"
    const val rows = "rows"
    const val copy = "copy"
    const val undo = "undo"
    const val example = "example"

    /** Drawn on a Mac only: Option types characters there, so it is never a shortcut. */
    const val macOption = "macOption"

    val groups: List<String> = listOf(move, edit, rows, copy, undo, example)

    /** The template data's name for the key names ([GridKeyNames.data]). */
    const val keys = "keys"
}

/**
 * The names of the keys the guide's copy writes through `${keys.…}` (issue #1989): [ctrl] before a letter (`Ctrl+` or a
 * Mac's `⌘`), [ctrlShift] before one taken with Shift too (`Ctrl+Shift+` or `⌘⇧`), and [enter] (`Enter`, a Mac's
 * `Return`). The grid takes Ctrl and ⌘ alike ([gridChordCtrl]); only the words differ.
 */
data class GridKeyNames(val ctrl: String, val ctrlShift: String, val enter: String) {
    /** The template data the guide's copy is evaluated with. */
    fun data(): Map<String, Any?> = mapOf(GRIDG.keys to mapOf("ctrl" to ctrl, "ctrlShift" to ctrlShift, "enter" to enter))

    companion object {
        val mac = GridKeyNames(ctrl = "⌘", ctrlShift = "⌘⇧", enter = "Return")
        val other = GridKeyNames(ctrl = "Ctrl+", ctrlShift = "Ctrl+Shift+", enter = "Enter")

        fun of(mac: Boolean): GridKeyNames = if (mac) this.mac else other
    }
}

/** Whether a browser's [platform] is Apple's -- a Mac, an iPad, an iPhone -- whose keyboards have ⌘ and Return. */
fun isApplePlatform(platform: String?): Boolean =
    platform != null && listOf("mac", "iphone", "ipad", "ipod").any { platform.lowercase().contains(it) }

/** Whether this browser runs on Apple's platforms: its `userAgentData`'s platform where it has one, else `platform`. */
fun browserIsApple(): Boolean {
    val nav = window.navigator.asDynamic()
    val platform = (nav.userAgentData?.platform as? String)?.ifBlank { null } ?: (nav.platform as? String)
    return isApplePlatform(platform)
}

/**
 * The guide's sections as Markdown (issue #1989): each group of [GRIDG.groups] the copy has, and on a Mac [GRIDG.macOption],
 * with the keys named for it ([GridKeyNames]). A group emptied by a client's copy is left out; so is one whose template
 * cannot be evaluated, rather than failing the grid over its guide. Empty -- no copy yet, or every group emptied -- and
 * the grid draws no link.
 */
fun gridGuideSections(copy: Copy, mac: Boolean): List<String> {
    val data = GridKeyNames.of(mac).data()
    val keys = GRIDG.groups + if (mac) listOf(GRIDG.macOption) else emptyList()
    return keys.mapNotNull { key ->
        val text = copy.opt(GRIDG.ns, key)?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        try {
            text.evalTemplate(data, resolver = copy.fragmentResolver()).trim().ifEmpty { null }
        } catch (_: KdrException) {
            null
        }
    }
}

/** The id of a grid's guide, which its link names as what it opens. */
fun gridGuideId(gridId: String): String = "$gridId-guide"

/** The guide's link, for the grid's bar: closed it says [GRIDG.link]'s words, open [GRIDG.hide]'s. */
fun ChildrenBuilder.gridGuideLink(copy: Copy, gridId: String, open: Boolean, onToggle: () -> Unit) {
    button {
        className = ClassName("what-is-this-link data-grid-guide-link")
        asDynamic()["type"] = "button"
        asDynamic()["aria-expanded"] = open
        asDynamic()["aria-controls"] = gridGuideId(gridId)
        onClick = { onToggle() }
        +if (open) copy.t(GRIDG.ns, GRIDG.hide, "Hide shortcuts") else copy.t(GRIDG.ns, GRIDG.link, "Keyboard and shortcuts")
    }
}

/** The guide itself, under the grid while it is open: each section a block of Markdown. */
fun ChildrenBuilder.gridGuidePanel(gridId: String, sections: List<String>) {
    div {
        id = ElementId(gridGuideId(gridId))
        className = ClassName("what-is-this-text data-grid-guide")
        sections.forEachIndexed { at, section ->
            Markdown {
                key = at.toString().unsafeCast<Key>()
                source = section
            }
        }
    }
}
