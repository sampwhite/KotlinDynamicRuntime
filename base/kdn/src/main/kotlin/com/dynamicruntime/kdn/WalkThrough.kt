package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.ComponentImageDef
import com.dynamicruntime.common.content.DOCORDER
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.componentImage

/**
 * The walk-through (issue #1429): a page for a person signed in to a reference deployment that takes them through the
 * site one step at a time, with what to choose and what to type: a client the configuration assistant builds from a
 * description first (issue #2152), then the conference demo, the client configured by hand, and the API. Linked from the
 * signed-in visitor's home page (the `reference` flavor's `walkThrough` copy), and offered second on the Documents
 * list (issue #1632), as the most approachable way in. On GitHub it reads as a page like any other.
 *
 * The tables of what the reader types are entered by `PublicWalkThroughTest`, and by `WalkThroughAssistantTest` for the
 * part the assistant builds, through the endpoints the pages use, so the page cannot fall behind the product without a
 * failing build. [WalkThroughPage] reads them.
 */
@Suppress("ConstPropertyName")
object WalkThrough {
    /** Its doc id: the build copies `docs/walk-through.md` onto the classpath under its own name. */
    const val docId = "walk-through"
    const val sourcePath = "docs/walk-through.md"

    val doc = MarkdownDocDef(
        docId, "A walk-through", sourcePath,
        "Try the site one step at a time: have the AI assistant build what you describe, join a demo, and configure a client yourself.",
        order = DOCORDER.walkThrough,
    )

    /** How many parts the page has, each opening with its banner. */
    const val partCount = 4

    /**
     * Each part's banner (issue #1463): kept in the repository at `docs/images/walk-part<n>.svg`, which the page names
     * it by, so it draws on GitHub from the file and in the app from the image served from it. The build copies the files
     * onto the classpath.
     */
    val images: List<ComponentImageDef> = (1..partCount).map {
        componentImage("kdr:walkPart$it", "walk-part$it.svg", sourcePath = "docs/images/walk-part$it.svg")
    }
}
