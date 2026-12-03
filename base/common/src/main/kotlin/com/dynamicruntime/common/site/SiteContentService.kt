package com.dynamicruntime.common.site

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.http.request.ContentServer
import com.dynamicruntime.common.http.request.ContextFocus
import com.dynamicruntime.common.http.request.RequestHandler
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.startup.ServiceInitializer

/**
 * What the node serves under its content root, `/cp` (issue #2006): the pages of the live member site that serves its
 * pages here ([MemberSites.pagesSite]), offered every request under the root. With no such site, the root itself opens
 * the web application, and anything under it is not found.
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
        MemberSites.pagesSite(cxt.instanceConfig)?.pages?.let { return it.serve(cxt, handler) }
        if (handler.appPath != "/") return false
        handler.sendRedirect("/${RequestService.get(cxt).appContextRoot}")
        return true
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "SiteContentService"
    }
}
