package com.dynamicruntime.common.site

import com.dynamicruntime.common.content.ContentResources
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.http.request.ContentServer
import com.dynamicruntime.common.http.request.ContextFocus
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.startup.ServiceInitializer

/**
 * What the node serves under its content root, `/cp` (issue #2006): the pages of the live member sites that serve theirs
 * here ([MemberSites.pagesSites]), one at the root and each other under it by name (`/cp/staff/`, issue #2144). Each is
 * offered every request under its address, with the address stripped ([RequestHandler.pagesRoot]), so a site is the same
 * at either. With no such site, the root itself opens the web application, and anything under it is not found.
 *
 * A page of the site is shown only to a visitor who is anonymous or signed in to the site's client, and anyone else is
 * shown a placeholder instead ([SitePlaceholder], issue #2023), unless the site is shown to everyone
 * ([SiteDef.shownToEveryone], issue #2094). Decided here, where every site's pages pass, so a site serving its pages
 * with a content server of its own is held to it too.
 *
 * Serving a site's pages here is for local development and small deployments. A large one serves its member app from
 * the business's own web server or behind its edge, and the site is declared all the same, for the client its visitors
 * join and the calls its pages make.
 */
class SiteContentService : ServiceInitializer, ContentServer {
    override val serviceName: String = SiteContentService.serviceName

    /** Registers this content server with the dispatcher (idempotent). */
    override fun checkInit(cxt: KdrCxt) {
        RequestService.get(cxt).addContentServer(this)
    }

    override fun serve(cxt: KdrCxt, handler: RequestHandler): Boolean {
        if (handler.focus != ContextFocus.content) return false
        val placed = MemberSites.pagesSiteAt(cxt.instanceConfig, handler.appPath)
        val site = placed?.def
        val pages = site?.pages
        if (site != null && pages != null) {
            if (handler.appPath == placed.root.ifEmpty { "/" } && !handler.target.endsWith("/")) {
                // The site's address without its slash, `/cp` or `/cp/staff`, is sent to the one with it, which the pages'
                // relative links are written against, and where the site's first page is known for a page below.
                if (!handler.isRead) return false
                handler.sendRedirectToFolder()
                return true
            }
            handler.pagesRoot = placed.root
            if (!SitePlaceholder.isPage(handler)) return pages.serve(cxt, handler)
            // A page answers by who asks (issue #2023), so a cache in front must not hand one visitor's answer to another.
            handler.addResponseHeader(ContentResources.varyHeader, ContentResources.varyByCookie)
            if (SitePlaceholder.admits(cxt, site)) return pages.serve(cxt, handler)
            SitePlaceholder.serve(cxt, handler, site)
            return true
        }
        if (handler.appPath != "/") return false
        handler.sendRedirect("/${RequestService.get(cxt).appContextRoot}")
        return true
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "SiteContentService"
    }
}
