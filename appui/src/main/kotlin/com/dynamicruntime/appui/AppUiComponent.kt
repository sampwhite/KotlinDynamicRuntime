package com.dynamicruntime.appui

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.ServiceEntry
import com.dynamicruntime.common.startup.service
import com.dynamicruntime.common.startup.ServiceInitializer

/**
 * The `appui` module's component. It contributes one regular service, [AppUiService], which registers itself with the
 * request dispatcher as a content server (serving the self-contained webapp under the `app`-focus context root), and one
 * endpoint, which says where the `embed.js` it serves is (issue #1977, [embedScriptSchema]). Modeled on the base
 * components and the `sample` module's component: a thin wiring shell that the launcher registers before boot.
 */
class AppUiComponent : ComponentDefinition {
    override val providerName: String = "appui"

    /** Core's root (issue #950). */
    override val ownerRoot: String = OWNR.kdrRoot

    /** The webapp host, which registers itself with the dispatcher as a content server during init. */
    override fun services(cxt: KdrCxt): List<ServiceEntry> = listOf(service(::AppUiService))

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addModule(embedScriptSchema(cxt))
    }
}
