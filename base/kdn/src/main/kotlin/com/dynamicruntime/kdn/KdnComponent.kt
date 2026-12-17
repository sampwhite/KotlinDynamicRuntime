package com.dynamicruntime.kdn

import com.dynamicruntime.common.content.ComponentImageDef
import com.dynamicruntime.common.content.FragmentAudience
import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.fragmentFiles
import com.dynamicruntime.common.content.fragmentInline
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.flavor.FLV
import com.dynamicruntime.common.flavor.FlavorContribution
import com.dynamicruntime.common.flavor.flavor
import com.dynamicruntime.common.gedra.GedraConfig
import com.dynamicruntime.common.gedra.workflow.WVF
import com.dynamicruntime.common.home.HCFG
import com.dynamicruntime.common.naming.OWNR
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.site.SiteDef
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.ServiceEntry
import com.dynamicruntime.common.startup.service
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.webasset.WebResourcesDef
import com.dynamicruntime.common.webasset.WRES
import com.dynamicruntime.common.webasset.webResources
import com.dynamicruntime.kdn.claimsdemo.ClaimsDemo
import com.dynamicruntime.kdn.claimsdemo.ClaimsDemoBootService
import com.dynamicruntime.kdn.claimsdemo.claimsDemoDocs
import com.dynamicruntime.kdn.claimsdemo.claimsDemoSimulationSchema
import com.dynamicruntime.kdn.confdemo.ConfDemo
import com.dynamicruntime.kdn.grantsdemo.GrantsDemo
import com.dynamicruntime.kdn.grantsdemo.GrantsDemoBootService
import com.dynamicruntime.kdn.grantsdemo.GrantsSite
import com.dynamicruntime.kdn.grantsdemo.grantsSite
import com.dynamicruntime.kdn.grantsdemo.grantsSiteCard
import com.dynamicruntime.kdn.grantsdemo.grantsSiteClientCard
import com.dynamicruntime.kdn.grantsdemo.grantsSiteFeatureCard
import com.dynamicruntime.kdn.grantsdemo.grantsDemoDocs
import com.dynamicruntime.kdn.grantsdemo.grantsDemoSimulationSchema
import com.dynamicruntime.kdn.confdemo.ConfDemoBootService
import com.dynamicruntime.kdn.confdemo.confDemoConfigs
import com.dynamicruntime.kdn.confdemo.confDemoDocs
import com.dynamicruntime.kdn.confdemo.confDemoSimulationSchema

/**
 * The `kdn` module's component. It contributes a small sample schema in its own namespace, proving that
 * schema from more than one component/module is assembled into a single compiled store at startup. Its
 * services are ported in later issues.
 *
 * It used to also contribute the `demo` endpoints -- greeting/calc/fibonacci/todos -- which existed to give
 * the endpoint portal (since removed, issue #2006) forms with real input to render. They were removed once the runtime had endpoints of
 * its own worth rendering: `/schema/sample` and `/schema/complex` exercise choices, dates, numbers, booleans,
 * deep `$ref`s and recursion, and unlike the demo ones they are the actual subject of a test.
 */
@Suppress("CollectionConcatenationToBuildCollection")
class KdnComponent : ComponentDefinition {
    override val providerName: String = "kdn"

    /** Core's root (issue #950). */
    override val ownerRoot: String = OWNR.kdrRoot

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addModule(
            schemaModule(cxt, "kdr.kdn") {
                type("RuntimeInfo") {
                    type = SCT.kObject
                    property("ready", "Whether the runtime is ready.", required = true) { type = SCT.boolean }
                }
            }
        )
        // The conference demo's simulation (issue #1137): test-only, so it exists on a test instance alone.
        collector.addModule(confDemoSimulationSchema(cxt))
        // The grants demo's (issue #1799), likewise test-only.
        collector.addModule(grantsDemoSimulationSchema(cxt))
        // The claims demo's (issue #1897), likewise test-only.
        collector.addModule(claimsDemoSimulationSchema(cxt))
    }

    /**
     * The conference demo's documentation (issue #1137), the developer docs `docs/demo-client/` holds, the walk-through
     * that starts with the demo (issue #1429), the grants demo's, which `docs/grants-demo/` holds (issue #1799), and the
     * claims demo's, which `docs/claims-demo/` holds (issue #1897).
     */
    override fun docs(cxt: KdrCxt): List<MarkdownDocDef> =
        confDemoDocs() + grantsDemoDocs() + claimsDemoDocs() + WalkThrough.doc + SitePolicies.declared(cxt)

    /** The walk-through's banners, one opening each part (issues #1429, #1463). */
    override fun images(cxt: KdrCxt): List<ComponentImageDef> = WalkThrough.images + ConfDemo.images + GrantsSite.images

    /**
     * The conference demo's copy (issue #1139): a fragment file its logistics layout pulls a heading and a description
     * from, so the docs can show copy that lives in a file and a client's overlay can reword.
     */
    override fun fragments(cxt: KdrCxt): List<FragmentSource> =
        fragmentFiles(ConfDemo.fragmentFile, shownOn = "the conference demo's workshop logistics form") +
            // The help line under each demo workflow's title (issue #1221), empty as shipped, so none shows: the
            // keys an overlay fills -- the `reference` flavor's links to the walkthrough -- and the check holds it to.
            fragmentInline(
                WVF.helpFile, origin = "KdnComponent", isOverlay = false, audience = FragmentAudience.backend,
                shownOn = "the conference demo's workflow pages, under the title", shownFor = ConfDemo.client,
            ) {
                namespace(ConfDemo.client) { ConfDemo.workflows.forEach { key(it, "") } }
            } +
            // The words on the grants demo's member site's pages (issue #2007), which its client may reword.
            fragmentFiles(GrantsSite.copyFile, shownOn = "the grants demo's member site's pages", shownFor = GrantsDemo.client)

    /** The grants demo's member site (issue #2007), live where a deployment names it in `KDR_SITES`. */
    override fun sites(cxt: KdrCxt): List<SiteDef> = listOf(grantsSite())

    /**
     * The home page's cards pointing to the grants demo's member site, where it is live: a signed-out visitor's (#2007),
     * the demo client's own (#2022), and, where a visitor can join the demo, the one featuring it on the public home page
     * (#2110).
     */
    override fun uiBlocks(cxt: KdrCxt): List<UiBlockSource> =
        buildList {
            if (GrantsSite.isLive(cxt)) {
                add(grantsSiteCard(providerName, GrantsSite.address(cxt)))
                add(grantsSiteClientCard(providerName, GrantsSite.address(cxt)))
            }
            if (GrantsSite.isReachedByJoining(cxt)) add(grantsSiteFeatureCard(providerName))
        }

    /**
     * The conference demo's bundles, declared in code where the deployment says so (issue #1668, [ConfDemo.fromCodeKey]);
     * none otherwise, when the demo is a data-only client its provisioning writes.
     */
    override fun gedraConfigs(cxt: KdrCxt): List<GedraConfig> =
        if (ConfDemo.fromCode(cxt)) confDemoConfigs(cxt, inCode = true) else emptyList()

    /**
     * The conference demo's brand mark (issue #1668), which the demo names where it is declared in code. No favicon, so
     * its tab keeps the deployment's.
     */
    override fun webResources(cxt: KdrCxt): List<WebResourcesDef> =
        listOf(
            webResources(ConfDemo.webResources, brandMark = ConfDemo.brandMarkFile),
            // Gedra's (issue #1779), which the reference flavor makes the deployment's default.
            webResources(GedraBranding.webResources, shareImage = GedraBranding.shareImage),
        )

    /**
     * What kdn changes under a reference deployment (issue #1221): the conference demo is declared in code (issue #1668)
     * and its users provisioned as the node starts, each of its workflow pages links to the walkthrough page that explains
     * it, and a signed-in visitor's home page links to the walk-through (issue #1429).
     */
    override fun flavors(cxt: KdrCxt): List<FlavorContribution> = listOf(
        flavor(FLV.reference) {
            set(ConfDemo.fromCodeKey, true)
            set(ConfDemo.provisionAtBootKey, true)
            // The grants demo (issue #1799), provisioned as the node starts, so a visitor finds it to join.
            set(GrantsDemo.provisionAtBootKey, true)
            // The claims demo (issue #1897), likewise.
            set(ClaimsDemo.provisionAtBootKey, true)
            // The grants demo's member site (issue #2007), whose pages the node serves under `/cp`.
            default(SITE.liveEnvVar, GrantsSite.name)
            // dynamicruntime.org's privacy policy and terms (issue #1711), which every page then links to, and its About
            // page (issue #1769), which the footer does.
            set(HCFG.privacyPolicyDoc, SitePolicies.privacyDocId)
            set(HCFG.termsOfServiceDoc, SitePolicies.termsDocId)
            set(HCFG.aboutDoc, SitePolicies.aboutDocId)
            // Gedra's web resources as the deployment's default (issues #1769, #1779): its link-preview image, in place
            // of the runtime's; every other image is the built-in one.
            set(WRES.defaultKey, GedraBranding.webResources)
            omnibusOverlay("kdrConfDemoReference")
        },
    )

    override fun services(cxt: KdrCxt): List<ServiceEntry> =
        listOf(service(::ConfDemoBootService), service(::GrantsDemoBootService), service(::ClaimsDemoBootService))
}
