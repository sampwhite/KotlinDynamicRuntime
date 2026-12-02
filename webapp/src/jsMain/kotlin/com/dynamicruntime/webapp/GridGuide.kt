package com.dynamicruntime.webapp

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.home.GKEYS
import com.dynamicruntime.common.home.GRIDG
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

/**
 * The names of the keys the guide's copy writes through `${keys.…}` ([GKEYS], issue #1989): [ctrl] before a letter
 * (`Ctrl+` or a Mac's `⌘`), [ctrlShift] before one taken with Shift too (`Ctrl+Shift+` or `⌘⇧`), [enter] (`Enter`, a Mac's
 * `Return`), [alt] before an arrow that moves rows (`Alt+` or a Mac's `⌥`), and [home], [end], [pageUp], and
 * [pageDown], which a Mac laptop types as Fn and an arrow. The grid takes Ctrl
 * and ⌘ alike ([gridChordCtrl]), and the browser reports Fn+← as Home; only the words differ.
 */
data class GridKeyNames(
    val ctrl: String,
    val ctrlShift: String,
    val enter: String,
    val alt: String,
    val home: String,
    val end: String,
    val pageUp: String,
    val pageDown: String,
) {
    /** The template data the guide's copy is evaluated with: each of [GKEYS.names], under [GKEYS.keys]. */
    fun data(): Map<String, Any?> = mapOf(
        GKEYS.keys to mapOf(
            GKEYS.ctrl to ctrl,
            GKEYS.ctrlShift to ctrlShift,
            GKEYS.enter to enter,
            GKEYS.alt to alt,
            GKEYS.home to home,
            GKEYS.end to end,
            GKEYS.pageUp to pageUp,
            GKEYS.pageDown to pageDown,
        ),
    )

    companion object {
        val mac = GridKeyNames(
            ctrl = "⌘",
            ctrlShift = "⌘⇧",
            enter = "Return",
            alt = "⌥",
            home = "Fn+←",
            end = "Fn+→",
            pageUp = "Fn+↑",
            pageDown = "Fn+↓",
        )
        val other = GridKeyNames(
            ctrl = "Ctrl+",
            ctrlShift = "Ctrl+Shift+",
            enter = "Enter",
            alt = "Alt+",
            home = "Home",
            end = "End",
            pageUp = "Page Up",
            pageDown = "Page Down",
        )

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

/**
 * The guide's link, for the grid's bar: closed it says [GRIDG.link]'s words, open [GRIDG.hide]'s -- the app's own where
 * the copy leaves them empty, so the link is never a button with no words.
 */
fun ChildrenBuilder.gridGuideLink(copy: Copy, gridId: String, open: Boolean, onToggle: () -> Unit) {
    button {
        className = ClassName("what-is-this-link data-grid-guide-link")
        asDynamic()["type"] = "button"
        asDynamic()["aria-expanded"] = open
        asDynamic()["aria-controls"] = gridGuideId(gridId)
        onClick = { onToggle() }
        +when {
            open -> gridGuideLinkWords(copy, GRIDG.hide, "Hide shortcuts")
            else -> gridGuideLinkWords(copy, GRIDG.link, "Keyboard and shortcuts")
        }
    }
}

/** The link's words at [key], or [dflt] where the copy has none or leaves them blank. */
fun gridGuideLinkWords(copy: Copy, key: String, dflt: String): String = copy.opt(GRIDG.ns, key)?.trim()?.ifEmpty { null } ?: dflt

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
