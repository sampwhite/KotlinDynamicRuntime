package com.dynamicruntime.appui

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCT

private const val embedScriptType = "EmbedScript"

/**
 * Where `embed.js` is, and its integrity hash (issue #1977): what a site's developer puts in a page's script tag,
 *
 * ```html
 * <script defer src="/wa/embed.js:1a2b3c" integrity="sha384-..." crossorigin="anonymous"></script>
 * ```
 *
 * so the page loads exactly the script it was written for, and a browser refuses any other. Both change with each
 * build of the script, so a page is updated when its node is, from this endpoint's answer. In `appui`, which serves the
 * script ([AppUiService.embedScript]).
 */
fun embedScriptSchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.embed") {
    type(embedScriptType) {
        type = SCT.kObject
        description = "Where embed.js is, and its integrity hash, for a site's page."
        property(EMBED.src, "The script's address with its content hash, under the web app's root: a script tag's src.", required = true)
        property(
            EMBED.integrity,
            "The script's Subresource Integrity hash (sha384-...): a script tag's integrity, so a browser runs only this script.",
            required = true,
        )
    }

    generalEndpoint(
        EMBED.scriptInfoPath, "Where embed.js is, and its integrity hash, for a site's page to load it (issue #1977).",
        HttpMethod.GET, outputRef = embedScriptType,
    ) { c, _ ->
        AppUiService.get(c).embedScript(c)
            ?: throw KdrException("This node's build includes no embed.js: its workspace leaves the embed module out.", code = EXC.notFound)
    }
}
