package com.dynamicruntime.common.startup

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.DebugTagDef
import com.dynamicruntime.common.context.DebugTags
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.content.DeclaredComponentImage
import com.dynamicruntime.common.content.FRAG
import com.dynamicruntime.common.content.IMGS
import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.content.MDOC
import com.dynamicruntime.common.content.MarkdownDocDef
import com.dynamicruntime.common.content.checkedMarkdownDocs
import com.dynamicruntime.common.home.sitePolicyFaults
import com.dynamicruntime.common.site.DeclaredSite
import com.dynamicruntime.common.site.MemberSites
import com.dynamicruntime.common.site.SITE
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.user.DeclaredPrincipal
import com.dynamicruntime.common.user.SVCP
import com.dynamicruntime.common.user.ServicePrincipals
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.webasset.DeclaredWebResources
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.webasset.WRES
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.context.SPAN
import com.dynamicruntime.common.context.TestTiming
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.flavor.DeployFlavors
import com.dynamicruntime.common.gedra.isSandboxClient
import com.dynamicruntime.common.logging.LogStartup

/**
 * VM global registry that assembles running instances from components. Startup is
 * assumed single-threaded per instance, but the registry guards its shared maps so
 * concurrent callers see a consistent view; the maps are `private` and every
 * access to them is synchronized.
 *
 * Typical use is via a module boot helper (e.g., kdn's `Startup`): pass the components to
 * [getOrCreateInstanceConfig] to build the instance, then [createCxt] for a context bound to it. The component
 * set is a **parameter, not VM-global state** (issue #524) -- so a test builds an instance from exactly the
 * components it names, and one test's fixture component cannot leak into another's instance. Ported from dn's
 * `InstanceRegistry`, reflection-free (services are factories, not `Class` tokens).
 */
object InstanceRegistry {
    private val instanceConfigs = HashMap<String, KdrInstanceConfig>()

    /** Each instance's setup as it was first built -- see [setupOf] -- so a reuse with another setup can be refused. */
    private val instanceSetups = HashMap<String, Map<String, Any?>>()
    /**
     * Each instance's services in the order they were initialized, instances in the order they were created (issue
     * #1921): what [NodeShutdown] reverses. Recorded as each service is bound, before it is initialized, so a boot
     * that fails part way still has what it started closed.
     */
    private val initOrder = LinkedHashMap<KdrInstanceConfig, MutableList<ServiceInitializer>>()

    /**
     * Each instance with its services, both in the reverse of the order they were made in: the order shutdown takes
     * them (issue #1921). An instance shares no service with another, so only the order within each matters.
     */
    fun shutdownOrder(): List<Pair<KdrInstanceConfig, List<ServiceInitializer>>> = synchronized(initOrder) {
        initOrder.entries.reversed().map { (config, services) -> config to services.reversed() }
    }

    /**
     * Returns the instance config for [instanceName], creating and fully initializing
     * it (schema gathered and compiled, services created and initialized) on first
     * request from [components]. Subsequent calls return the cached config without re-initializing.
     *
     * [components] is used **only when the instance is first created** (issue #524) -- like [overlay], it is
     * ignored on a cache hit, because the instance is already built. So a reused [instanceName] returns the
     * earlier instance and its earlier component set -- refused in the unit environment when they differ
     * (`requireSameSetup`), so a test shares an instance only by asking for the very setup it was built with.
     *
     * [stage] is how far the boot goes (issue #1289), [BootStage.ready] for a serving node; [services] names the
     * services a [BootStage.collected] boot runs, and is ignored at any other stage. A cached instance asked for at
     * another stage is refused in every environment: an instance booted part-way handed to code that expects a whole
     * one would fail far from the cause, or quietly do less.
     *
     * Asked for inside a timed test, it is the span `boot` [instanceName] of the test (issue #2002): what booting an
     * instance of its own cost it, and next to nothing for one already booted.
     */
    fun getOrCreateInstanceConfig(
        instanceName: String,
        components: List<ComponentDefinition>,
        overlay: Map<String, Any?> = emptyMap(),
        stage: BootStage = BootStage.ready,
        services: Set<String> = emptySet(),
    ): KdrInstanceConfig = TestTiming.timed(SPAN.boot, instanceName) { getOrCreate(instanceName, components, overlay, stage, services) }

    private fun getOrCreate(
        instanceName: String,
        components: List<ComponentDefinition>,
        overlay: Map<String, Any?>,
        stage: BootStage,
        services: Set<String>,
    ): KdrInstanceConfig {
        synchronized(instanceConfigs) {
            instanceConfigs[instanceName]?.let { existing ->
                val built = BootStage.of(existing)
                if (built != stage) {
                    throw KdrException(
                        "Instance '$instanceName' was booted to the '$built' stage and is now asked for at '$stage'. " +
                            "An instance booted part-way is never handed to code expecting another stage; use another name.",
                    )
                }
                requireSameSetup(instanceName, existing, components, overlay)
                return existing
            }

            val env = (overlay[ACFG.env] as? String) ?: System.getenv(KdrInstanceConfig.envName.name) ?: ENV.local
            // The boot role rides in on the overlay (issue #377): the launcher put it there, and it has to
            // reach the instance config every request later reads its environment through.
            val config = KdrInstanceConfig(instanceName, env, ENV.liveSource, overlay[ACFG.bootRole] as? String)
            config.putAll(overlay)
            val cxt = KdrCxt("startup", config)
            LogStartup.info(cxt, "Initializing instance '$instanceName'.")
            // The deployment flavors (issue #1218), resolved once and applied as soon as the deployment's own config
            // is in place -- before anything reads a value a flavor may set: the derived config just below, the
            // node's profile, and every component's load decision.
            DeployFlavors.resolve(cxt, components.sortedBy { it.loadPriority() })
            // Materialize lazily derived config (isTestInstance) now that env/overlay are settled and boot is
            // still single-threaded -- so it is computed before any request and visible when debugging.
            config.warmDerived()

            // What this node is, read once and threaded through every presence decision below (issue #433) --
            // the component gate, the service entries, and the schema the collector accepts.
            val node = NodeProfile.of(config)
            LogStartup.info(cxt, "Boot profile: $node.")

            // Components contribute schema into the collector; a startup service later compiles it.
            val collector = SchemaCollector(node)
            config.put(SchemaCollector.key, collector)

            val sortedComponents = components.sortedBy { it.loadPriority() }
            // Decided once, then reused: `isLoaded` is a predicate and was being asked twice, which quietly
            // made it a place where an effect would run twice too.
            //
            // Presence first, then isLoaded: the declaration decides, and the predicate may only narrow
            // further. A component excluded by role or tag is never asked, so its `isLoaded` cannot resurrect
            // it -- which is what makes the declarations answerable by reading them.
            val loaded = sortedComponents.filter { it.presence(cxt).admits(node) && it.isLoaded(cxt) }

            // Components contribute their own instance config before anything reads it (issue #386) -- ahead
            // of schema collection and of every service, including the startup tier that fixes node identity.
            for (component in loaded) {
                component.applyInstanceConfig(cxt)
            }
            // The member sites (issue #2006), each with who declared it, checked and the live ones resolved: before the
            // components contribute anything else, so one may ask where a site's pages are to link to them (issue #2144).
            val sites = loaded.flatMap { component -> component.sites(cxt).map { DeclaredSite(it, component.providerName) } }
            config.put(SITE.registryKey, sites)
            MemberSites.checkBoot(config, sites)
            // Fragment layers are collected alongside schema and for the same reason: a component knows what
            // it ships, and nothing else can find out (the classpath is not enumerable here).
            val fragmentSources = mutableListOf<FragmentSource>()
            val uiBlockSources = mutableListOf<UiBlockSource>()
            val docs = mutableListOf<MarkdownDocDef>()
            val debugTags = mutableListOf<DebugTagDef>()
            val images = mutableListOf<DeclaredComponentImage>()
            val webResources = mutableListOf<DeclaredWebResources>()
            val principals = mutableListOf<DeclaredPrincipal>()
            for (component in loaded) {
                // With the component in hand, so what it contributes is held to its owner root (issue #950).
                collector.contributingAs(cxt, component) {
                    component.addSchema(cxt, collector)
                    fragmentSources.addAll(component.fragments(cxt))
                    uiBlockSources.addAll(component.uiBlocks(cxt))
                    docs.addAll(component.docs(cxt))
                    debugTags.addAll(component.debugTags(cxt))
                    // With the owner root it is held to (issue #1339), checked when the images are read.
                    component.images(cxt).mapTo(images) { DeclaredComponentImage(it, component.providerName, component.ownerRoot) }
                    // Likewise the web resources packages (issue #1301), which a client's definition names.
                    component.webResources(cxt).mapTo(webResources) {
                        DeclaredWebResources(it, component.providerName, component.ownerRoot)
                    }
                    // The service principals it declares (issue #2033), with who declared them.
                    component.servicePrincipals(cxt).mapTo(principals) { DeclaredPrincipal(it, component.providerName) }
                    // Same loop, so every config is present before any service binds -- which is what lets
                    // SchemaService compile them, and #301 assemble over them, with nothing left to arrive.
                    for (config in component.gedraConfigs(cxt)) {
                        // An overlay filed under a sandbox (issue #940) is a layer of the sandbox's configuration,
                        // which its build assembles -- not a config taken now. Its fragment and UiBlock overlays go
                        // with it when the sandbox takes it.
                        if (isSandboxClient(config.gedraId.client)) {
                            collector.sandboxOverlays.add(config)
                            continue
                        }
                        // A config's fragment overlays travel with the config, so they are taken only when it is
                        // (issue #456) -- a bundle whose checks just failed must not still change what its
                        // client's people read.
                        if (collector.addGedraConfig(cxt, config)) {
                            fragmentSources.addAll(config.fragments)
                            uiBlockSources.addAll(config.uiBlocks)
                        }
                    }
                }
            }
            // The active deployment flavors' fragment overlays (issue #1219), from the components that loaded. Their
            // rank, not their place in this list, orders them in a merge.
            fragmentSources.addAll(DeployFlavors.get(cxt).fragmentLayers(loaded.map { it.providerName }.toSet()))
            // And the deployment's own copy for them, from the flavor directory (issue #1220), ranked above those.
            fragmentSources.addAll(DeployFlavors.get(cxt).deploymentCopyLayers(cxt))
            // Kept as declared, duplicates and all. Two components declaring the same file would once have
            // been collapsed by `.distinct()` on a list of file-id strings, and the equivalent for layers is a
            // trap: a layer's *content* is part of what it is, and no key over its other fields can see that
            // -- so two inline layers a component writes for one file, sharing the origin it naturally names
            // after itself, would be read as one statement and the second silently dropped.
            //
            // Nothing needs the dedupe. Folding a layer in twice is idempotent (the same keys are put over
            // themselves), the check derives its file list with its own `distinct()`, and a repeated resource
            // read happens once per boot.
            config.put(FRAG.registryKey, fragmentSources.toList())
            config.put(UIB.registryKey, uiBlockSources.toList())
            config.put(MDOC.registryKey, checkedMarkdownDocs(docs))
            // The site policies every page links to (issue #1711) must be documents that are there.
            sitePolicyFaults(config::get, docs).firstOrNull()?.let { throw KdrException("Site policies: $it") }
            config.put(DebugTags.registryKey, DebugTags.of(debugTags))
            config.put(IMGS.registryKey, images.toList())
            config.put(WRES.registryKey, webResources.toList())
            // The service principals (issue #2033), checked as declared; against the clients and endpoints by their service.
            ServicePrincipals.checkDeclared(principals)
            config.put(SVCP.registryKey, principals.toList())
            // The deployment's default web resources package (issue #1779) must be one a component declares.
            WRES.defaultFault(config.get(WRES.defaultKey).toOptStr(), webResources.mapTo(HashSet()) { it.def.id })?.let {
                throw KdrException("Web resources: $it")
            }

            val startupEntries = mutableListOf<ServiceEntry>()
            val serviceEntries = mutableListOf<ServiceEntry>()
            for (component in loaded.filter { it.isActive(cxt) }) {
                startupEntries.addAll(component.startupServices(cxt))
                serviceEntries.addAll(component.services(cxt))
            }

            config.put(BootStage.configKey, stage)
            when (stage) {
                // Only the services named, through checkInit: what a script working on the file store needs, and
                // nothing that reaches the database (issue #1289).
                BootStage.collected -> {
                    val started = bindAndInitServices(cxt, node, startupEntries + serviceEntries, runReady = false, only = services)
                    val missing = services - started.toSet()
                    if (missing.isNotEmpty()) {
                        throw KdrException("No service named ${missing.sorted().joinToString(", ")} is registered on this node.")
                    }
                }
                BootStage.initialized -> {
                    bindAndInitServices(cxt, node, startupEntries, runReady = false)
                    bindAndInitServices(cxt, node, serviceEntries, runReady = false)
                }
                BootStage.ready -> {
                    bindAndInitServices(cxt, node, startupEntries)
                    bindAndInitServices(cxt, node, serviceEntries)
                }
            }
            if (stage != BootStage.ready) {
                LogStartup.info(cxt) {
                    "Booted to the '$stage' stage: " + if (stage == BootStage.collected) {
                        "services ${services.sorted().joinToString(", ").ifEmpty { "none" }}, through checkInit; no database."
                    } else {
                        "every service through checkInit; nothing started in the background."
                    }
                }
            }

            instanceConfigs[instanceName] = config
            instanceSetups[instanceName] = setupOf(components, overlay)
            return config
        }
    }

    /**
     * Creates each service from its factory and publishes it into the instance config
     * under its [ServiceInitializer.serviceName] (a later factory with the same name
     * replaces an earlier one -- useful for tests), then runs the three idempotent
     * lifecycle passes across the registered set -- the last only when [runReady] (issue #1289). With [only], a
     * service not named there is built, to learn its name, and dropped unpublished. Returns the names of the services
     * published.
     */
    fun bindAndInitServices(
        cxt: KdrCxt,
        node: NodeProfile,
        entries: List<ServiceEntry>,
        runReady: Boolean = true,
        only: Set<String>? = null,
    ): List<String> {
        val config = cxt.instanceConfig
        val names = mutableListOf<String>()
        for (entry in entries) {
            // Filtered before the factory runs, which is the reason presence is an entry rather than data on
            // the service: the registry has to construct one to read its `serviceName`, so a service excluded
            // here is never built at all rather than built and discarded.
            if (!entry.presence.admits(node)) {
                continue
            }
            val service = entry.factory()
            val name = service.serviceName
            if (only != null && name !in only) {
                continue
            }
            if (config.get(name) == null) {
                names.add(name)
            }
            config.put(name, service)
        }

        // Resolve the finally registered service per name, so a replacement wins.
        val services = names.map { config.get(it) as ServiceInitializer }
        // Recorded before any is initialized: a service that fails part way may already hold what shutdown closes.
        NodeShutdown.install()
        synchronized(initOrder) { initOrder.getOrPut(config) { mutableListOf() }.addAll(services) }
        for (service in services) service.onCreate(cxt)
        for (service in services) service.checkInit(cxt)
        if (runReady) {
            for (service in services) service.checkReady(cxt)
        }
        return names
    }

    /**
     * Refuses, in the [ENV.unit] environment, a reuse of [instanceName] whose [components] or [overlay] differ from
     * the ones it was built with (issue #1075). A cache hit ignores both, so without this a test naming an existing
     * instance with another setup would silently run against the first test's -- testing something it did not ask
     * for. Shared test instances are declared once with their whole setup, which this keeps honest. Outside unit
     * tests a launcher boots one instance per name, and nothing is asked.
     */
    private fun requireSameSetup(instanceName: String, existing: KdrInstanceConfig, components: List<ComponentDefinition>, overlay: Map<String, Any?>) {
        if (existing.env != ENV.unit) return
        val built = instanceSetups[instanceName] ?: return
        val asked = setupOf(components, overlay)
        if (asked != built) {
            throw KdrException(
                "Instance '$instanceName' was built with $built and is now asked for with $asked. A cached instance " +
                    "keeps its first setup, so a test with another setup needs an instance of its own name -- or the " +
                    "shared instance that has that setup.",
            )
        }
    }

    /**
     * An instance's setup in comparable form: its component classes, and its overlay with each value reduced to
     * something with a value's equality. A plain value (text, number, flag, and lists and maps of them) is kept; any
     * other object -- a key source, a lambda, a fixture made per call -- is reduced to its class, since a fresh one
     * per call is the same setup asked for again, not a different one.
     */
    private fun setupOf(components: List<ComponentDefinition>, overlay: Map<String, Any?>): Map<String, Any?> = linkedMapOf(
        "components" to components.map { it::class.qualifiedName ?: it::class.toString() }.sorted(),
        "overlay" to overlay.toSortedMap().mapValues { comparable(it.value) },
    )

    private fun comparable(value: Any?): Any? = when (value) {
        null, is String, is Number, is Boolean, is Enum<*> -> value
        is Map<*, *> -> value.entries.associate { it.key.toString() to comparable(it.value) }.toSortedMap()
        is Iterable<*> -> value.map { comparable(it) }
        else -> "<${value::class.qualifiedName ?: value::class}>"
    }

    /** Creates a top-level context bound to the given instance config. */
    fun createCxt(cxtName: String, config: KdrInstanceConfig): KdrCxt = KdrCxt(cxtName, config)
}
