package com.dynamicruntime.common.site

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.content.FragmentAudience
import com.dynamicruntime.common.content.MarkdownFragmentService
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.util.toOptStr

private const val siteCopyType = "SiteCopy"

/**
 * A live member site's copy (issue #2007): a fragment file as the site's client says it, for the site's pages to show
 * the client's own words, which its administrators change without code.
 *
 * Its own endpoint rather than the content server's fragment files, which answer in the caller's client's words: a
 * site's visitor is not signed in, so has no client, and a page may not choose one. A page names its site, and the
 * deployment's declaration of the site says whose words they are. Only a file the web app is also served is answered
 * here; a backend file stays on the server. Fragment content is public data either way, as the content server says.
 */
fun siteCopySchema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.site") {
    type(siteCopyType) {
        type = SCT.kObject
        description = "A fragment file in a live member site's client's words."
        property(EMBED.client, "The client whose words they are: the site's.", required = true)
        property(EMBED.copy, "The file's copy, by namespace and then key, each value Markdown.", required = true) {
            mapOfValues { mapOfValues { type = SCT.string } }
        }
    }

    generalEndpoint(
        EMBED.siteCopyPath,
        "A live member site's copy (issue #2007): a fragment file in the words of the client the site's visitors join, for " +
            "the site's pages to show.",
        HttpMethod.GET,
        outputRef = siteCopyType,
        inputFields = {
            field(EMBED.siteParam, "The live member site, by name, whose client's words to answer in.", required = true)
            field(EMBED.fileParam, "The fragment file, by id: one the web app is served too.", required = true)
        },
    ) { c, request ->
        val site = MemberSites.forVisitor(c, request[EMBED.siteParam].toOptStr().orEmpty())
        val file = request[EMBED.fileParam].toOptStr().orEmpty()
        val effective = MarkdownFragmentService.get(c).effectiveFragmentsFor(c, file, site.client)
            ?.takeIf { it.found && it.audience != FragmentAudience.backend }
            ?: throw KdrException("No copy file '$file'.", code = EXC.notFound)
        mapOf(EMBED.client to site.client, EMBED.copy to effective.content)
    }
}
