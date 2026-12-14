package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.cfact.CFactDef
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.content.FragmentMapBuilder
import com.dynamicruntime.common.content.FragmentSource
import com.dynamicruntime.common.content.fragmentInline
import com.dynamicruntime.common.context.KdrCxtBase
import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.counter.CounterDef
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.fileref.FREF
import com.dynamicruntime.common.fileref.FileRefDef
import com.dynamicruntime.common.gedra.report.ClientReport
import com.dynamicruntime.common.gedra.report.RDEF
import com.dynamicruntime.common.gedra.report.ReportBuilder
import com.dynamicruntime.common.gedra.report.UnreadReport
import com.dynamicruntime.common.gedra.report.clientReportResult
import com.dynamicruntime.common.gedra.report.parseClientReport
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.WfDef
import com.dynamicruntime.common.gedra.workflow.WfDefBuilder
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfParams
import com.dynamicruntime.common.gedra.workflow.WfParamsBuilder
import com.dynamicruntime.common.gedra.workflow.UnreadWorkflow
import com.dynamicruntime.common.gedra.workflow.WfTemplateLookup
import com.dynamicruntime.common.gedra.workflow.expandWorkflowTemplate
import com.dynamicruntime.common.gedra.workflow.parseWfDef
import com.dynamicruntime.common.schema.SchTypeBuilder
import com.dynamicruntime.common.schema.SchTypesBuilder
import com.dynamicruntime.common.schema.qualifyTypeName
import com.dynamicruntime.common.uiblock.UiBlockBuilder
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.uiblock.uiBlockOverlay
import com.dynamicruntime.common.util.Parsed
import com.dynamicruntime.common.util.toOptStr
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * One trait: a `traitId`, the entry type it generates, and the gedra kinds that may carry it (issue #298).
 *
 * The trait is the *definition*; the entry type is what the definition produces, and an entry stored on a
 * gedra is an instance of that type. Keeping the three straight is most of what you need to understand this layer.
 *
 * [traitId] is unique within a **client's view** (issue #807): a global trait's id across every client and every
 * kind, a client's own trait's id within that client. Two clients may each declare the same id and get their own;
 * no client may reuse a global one. That is what lets stored data carry a bare trait id and nothing else: the
 * gedra holding an entry names its client, and the id resolves among that client's own traits and the global ones,
 * which never share an id. [typeName] is namespaced, because two configs may each want a `NameEntry`. The
 * namespace scopes the *types* traits create, never the traits themselves.
 */
class GedraTrait(
    /** Its id -- unique within its client's view (see the class note) -- and a stored entry's discriminator value. */
    val traitId: String,
    /** Fully qualified name of the entry type this trait generated. */
    val typeName: String,
    /** The gedra kinds that may carry an entry of this trait; never empty. */
    val appliesTo: Set<GedraDataType>,
    /**
     * The schema of the trait's own `data` — the shape under [GE.data] in an entry of this trait (issue #337).
     *
     * Held here because a trait *is* its definition, and its data shape is the largest part of that. It was
     * previously reachable only by finding [typeName] in the built `$defs` and reading a property off it,
     * which made every consumer depend on the layout of a document rather than on the trait.
     *
     * It is what a second manufactured type is built from: the entry union declares complete entries, and the
     * patch's edit union declares the same data beside an action, so both are generated from *this* rather
     * than one from the other. Either a `$ref` to a named type or an inline object, depending on how the trait
     * was authored — the two are equivalent to a reader and neither is normalized here.
     */
    val dataSchema: Map<String, Any?>,
    /**
     * When set, this is a **state** trait rather than a data trait (issue #597), and this is its classification:
     * [StateTraitClass.derived] (a projection a batch may recompute) or [StateTraitClass.asserted] (a human or
     * external act a batch must not touch). Null for an ordinary data trait -- the flavor that partitions the
     * two, since both share this class and one id space. Carried on the trait, the same reason
     * [appliesTo] is, so the state write path and the later batch / authorization phases read
     * it off the trait rather than parsing it back out of the generated schema.
     */
    val stateClass: StateTraitClass? = null,
    /**
     * Whether a client takes the trait, if it is global, by including a group ([CLD.allGlobal]), and so whether it is in
     * the global unions, which are what such a client runs. False for a trait that means something only to a client that
     * asks for it: [GT.ftype] (issue #1902), which a client supports by defining ftypes.
     */
    val joinsGroups: Boolean = true,
    /**
     * The trait's **write rule** (issue #2065): a cfact expression that must hold for an entry of it to be added, changed,
     * or removed, or null for a trait written at any time. It is judged against the facts of the form and of the workflows
     * it is in, as stored before the write, whoever writes; a new form has none. Beside the data schema rather than in it:
     * the value is valid either way, and what is already stored stays so when the rule stops holding.
     *
     * Unlike a workflow's lock (`WfLock`), which holds only while the form is in the workflow, the rule always applies, on
     * a create and an import too. `TraitWriteRules` in `base/common` enforces it.
     */
    val writeWhen: String? = null,
    /** What a person is told when [writeWhen] does not hold, as a backend template; null for a sentence naming the trait. */
    val writeMessage: String? = null,
    /**
     * The trait's **read rule** (issue #2077): a cfact expression that must hold for a caller to be given an entry of it,
     * or null for a trait anyone who sees the form may read. It is judged against what [writeWhen] sees -- the facts of the
     * form and of the workflows it is in -- and the caller's own: the request's facts, a client's label facts, and
     * `kdr:isOwner`. A client's administrators always pass. A caller it does not let in may not write the trait either.
     *
     * It covers the whole trait, so a private note is a trait of its own. The form's own reads leave out what it hides
     * before anything is returned, as do the forms list (issue #2078), whose search, sort, and suggestions find nothing
     * by it, and a site's forms; a file is read through a form only when a trait the caller may read links it there, and
     * one only hidden traits link is read directly only by its uploader. What the server reads for itself -- a task's
     * status, an approval, a guard -- stays whole.
     * `TraitReadRules` in `base/common` enforces it.
     *
     * Theme: #RDRUL.
     */
    val readWhen: String? = null,
) {
    override fun toString(): String = "$traitId -> $typeName"
}

/**
 * One **config** trait (issue #316): a trait whose entries are stored on a config bundle rather than on a data
 * gedra -- the client definition, a workflow, a schema definition -- which is how a database gets to answer
 * *when* and *by whom* about configuration, the thing source-declared config never needed.
 *
 * A **sibling** of [GedraTrait], not a widening of its [GedraTrait.appliesTo] to `Set<GedraKind>`. The
 * widening would admit a combination that means nothing (one trait on a form document and on a config
 * bundle), and every runtime consumer of a data trait's binding filters `kind in appliesTo` with a data kind --
 * the entry and edit unions, the patch keying -- so a config trait in that collection would have to be filtered
 * back out of each. Kept apart instead, the way [GedraConfig.stateTraits] is kept apart from
 * [GedraConfig.traits], so the data machinery never sees one. The two still share one global trait-id space
 * and one namespace of generated types.
 *
 * Config traits are **hardwired**: what may be stored into config is fixed by the runtime, never contributed by
 * a component and never authored by a client. So they are few, and complex where a data trait is a handful of
 * fields; see `coreConfigTraits`.
 */
class GedraConfigTrait(
    /** Globally unique id, and the discriminator value in a stored entry -- shared space with data traits. */
    val traitId: String,
    /** Fully qualified name of the entry type this trait generated. */
    val typeName: String,
    /** The config kinds that may carry an entry of this trait; never empty. */
    val appliesTo: Set<GedraConfigType>,
    /** The schema of the trait's own `data`, as [GedraTrait.dataSchema] is. */
    val dataSchema: Map<String, Any?>,
) {
    override fun toString(): String = "$traitId -> $typeName"
}

/**
 * How a **state** trait behaves under recomputation, and who may write it (issue #597, decision 2 of the gedra
 * states design). The flag is set once on the trait declaration and decides both, so the two questions -- "is a
 * batch safe to overwrite this?" and "may this actor write it?" -- cannot come to disagree.
 */
@Suppress("EnumEntryName")
enum class StateTraitClass {
    /**
     * A projection of (data + current definitions) -- core details completeness, eligibility, computed cfacts.
     * A batch job may recompute and overwrite it, because nothing it holds is an authority a recompute could destroy.
     */
    derived,

    /**
     * A human or external act -- an approval, a sign-off, a captured third-party report. A batch must never
     * recompute it away, and only an authorized actor may write it.
     */
    asserted,
}

/**
 * Where a [GedraConfig] came from (issue #839), which decides how a problem found in it is treated: a defect in
 * [source] config refuses the boot outside production, while one in [stored] config is forgiven -- logged,
 * dropped at the smallest grain, and recorded -- everywhere but unit tests.
 *
 * The names are wire values and stay; the UI and the documents say **code-defined** for [source] and **configured**
 * for [stored] (issue #1570), naming what a person can change rather than where it is kept: a client defined in code
 * changes with a release, and a configured one is changed in the app.
 */
@Suppress("EnumEntryName")
enum class GedraConfigOrigin {
    /** Declared in code by a component: shown as "code" or "code-defined". */
    source,

    /** Read back from the database, configuration made in the app: shown as "configured". */
    stored,
}

/**
 * A bundle of definitions — traits now, workflows later — carrying its own identity (issue #298), and
 * optionally the definition of the client it is filed under (issue #343).
 *
 * Bundling is the direction #292 settled on rather than an implementation convenience. Traits and the
 * workflows that use them are defined *together*, so `$ref`s and workflow-to-trait links stay mostly inside
 * one object instead of spreading across many. Links between bundles remain possible and are meant to be
 * few, which is what would make an audit of cross-links worth having later.
 *
 * ### Identity
 *
 * A config carries a [GedraId] whose base id is its own **code-explicit name**: `gc.cd.global.coreTraits`.
 * Deterministic rather than minted, which is the "non-random id targets a specific config entity" case from
 * #287 — and it is what lets a config defined in code and one loaded from a database sit side by side
 * without either needing to know which the other is. A stored config's revision is the id's suffix (`~3`,
 * issue #612); an absent suffix means the active revision.
 *
 * ### The client segment is the activation scope
 *
 * The client in that id is not only ownership. It is how a deployment decides **which configs, or which
 * pieces of them, are active for a given client** — the mechanism behind a client seeing its own view of the
 * schema and endpoints rather than everybody's: a client's schema variant is global's with the overlays of the
 * configs filed under that client applied (issue #356).
 *
 * The consequence that matters today: a config is identified by its **full id**, never by [name] alone. Two
 * clients may each declare a `coreTraits`, and they are different configs. Anything that indexes configs by
 * name is correct only for as long as `global` is the only client — a condition nothing enforces and nobody
 * will remember.
 *
 * The same segment bounds **visibility**: a config owned by a client may reference definitions owned by that
 * client or by `global`, and no others. That is why two clients defining one trait id is harmless — neither
 * can see the other's. For `$ref` it holds **by construction**: a client's own types (its stored config, or a
 * component's config filed under that client) go into that client's overlays, never the global defs, and a
 * client's schema is the global defs plus its own overlays -- so a `$ref` to another client's type has nothing
 * to resolve against and is refused. A source type filed under no client is global, and anyone may name it.
 */
class GedraConfig(
    /** This config's identity; its base id is [name]. */
    val gedraId: GedraId,
    /** The namespace the config's generated types live in. */
    val namespace: String,
    /** Its traits, keyed by [GedraTrait.traitId]. */
    val traits: Map<String, GedraTrait>,
    /**
     * Its **state** traits (issue #597), keyed by [GedraTrait.traitId] -- kept apart from [traits] so the data
     * unions never see them; they manufacture a *state* union instead (globally only, since state has no
     * per-client variant). Each carries a non-null [GedraTrait.stateClass].
     */
    val stateTraits: Map<String, GedraTrait> = emptyMap(),
    /**
     * Its **config** traits (issue #316), keyed by [GedraConfigTrait.traitId] -- the traits a *stored*
     * configuration's entries are instances of. Kept apart from [traits] for the reason [stateTraits] is: the
     * data unions and the patch keying read [traits] and must never see one of these.
     */
    val configTraits: Map<String, GedraConfigTrait> = emptyMap(),
    /**
     * The `$defs` this config contributes, keyed by qualified type name.
     *
     * Both what its traits generated **and** any type it declared directly — `GedraConfigBuilder` extends
     * `SchTypesBuilder`, so a config can define ordinary types beside its traits. That is how a client-scoped
     * config carries schema of its own, augmented or wholly new, without a second place to declare it.
     */
    val defs: Map<String, Any?>,
    /**
     * The client this config defines, when it defines one (issue #343).
     *
     * A typed field beside [traits] rather than a row somewhere, because a client *is* a definition. At most
     * one: the config's [gedraId] already carries a client, so a bundle declaring two would have to file both
     * under one id. Null is the ordinary case -- most bundles add traits to a client somebody else declared.
     */
    val client: ClientDef? = null,
    /**
     * The customers this config declares (issue #1107). Only the platform declares one -- a source component, or
     * `hub`'s stored configuration -- and the load judges them all together, across every config
     * (`checkClientDefs`). A config copied for a sandbox or from a template carries none: a customer is declared
     * once, where it was written.
     */
    val customers: List<CustomerDef> = emptyList(),
    /**
     * The cfacts this config declares (issue #455) -- names its own data may then write in an expression.
     *
     * **Declaration only, never production.** A component is what makes a cfact true, because that takes
     * Kotlin; a config is data, and data has no place to put a computation. What a client declares here is
     * that a name *exists*, so an expression naming it parses -- which is exactly what a client needs before
     * it can author the data that uses it, and what lets the whole registry stay static per client.
     *
     * A client may only **add**. Redefining or removing a name a component declared is refused when the
     * registry is built, and the reason is the failure it prevents: an expression in shared, component-owned
     * data that parses everywhere except at one customer -- discovered by that customer. Additive-only keeps
     * every shared expression valid under every client's registry by construction rather than by a check
     * somebody has to remember to run.
     */
    val cfacts: List<CFactDef> = emptyList(),
    /**
     * The fragment overlays contributed by this config (issue #456) -- the copy its client reads in place
     * of the default.
     *
     * **Unlike a cfact, a client really can supply this**, and the difference is what each one *is*. A cfact
     * declaration needs Kotlin to decide it, which data has nowhere to put; a fragment overlay is a handful of
     * strings, which is exactly what configuration is made of. So this is the first thing a client's config
     * changes about what its people actually see.
     *
     * Always overlays, never a base: the base is the file the owning component ships, and a client replacing
     * it wholesale would drift out of step with every key that file later gains -- silently, since a missing
     * fragment renders its key path rather than failing.
     */
    val fragments: List<FragmentSource> = emptyList(),
    /**
     * The UiBlock overlays contributed by this config (issue #457) -- what its client's interface shows
     * where the deployment's own would show something else.
     *
     * Overlays only, as fragments are, and for the same reason: the base is the block its owning component
     * registered, and a client replacing one wholesale would drift out of step with every item that block
     * later gains -- silently, since an unmatched item is simply absent rather than an error.
     */
    val uiBlocks: List<UiBlockSource> = emptyList(),
    /**
     * The workflow definitions this config declares, keyed by workflow id (issue #533) -- the "workflows
     * later" this bundle was always going to carry, beside the traits they select from.
     *
     * A map keyed by id, as [traits] and [defs] are, because that is how a workflow is addressed: a client's
     * workflow of the same id **shadows** a global one for that client, which a keyed map states and an array
     * would have to search for. The id's client scope is the config's own, so a
     * [com.dynamicruntime.common.gedra.workflow.WfRef] pairs this config's id with a key of this map.
     */
    val workflows: Map<String, WfDef> = emptyMap(),
    /**
     * The trait-usage rules this config declares (issue #537) -- how its client presents a trait in a listing.
     * A list rather than a map: a client may present two traits, and order is the column order.
     */
    val usages: List<ClientTraitUsage> = emptyList(),
    /**
     * The named reports this config declares, keyed by report id (issue #979) -- the columns a client's forms are
     * shown with. Keyed as [workflows] are, since a report is addressed by its id. A component's ids are rooted and a
     * client's bare (#921), so a client's never shadows a global one: it sees both.
     */
    val reports: Map<String, ClientReport> = emptyMap(),
    /**
     * The report definitions a **stored** config holds that could not be read, by slot key (issue #979). A report is
     * presentation, so one that no longer parses -- a combine a later release renamed, a hand edit -- costs only
     * itself: it is left out of [reports] and the loader reports it, rather than failing the whole config and the
     * client definition with it. Kept verbatim and written back on every write ([UnreadReport]), so an edit of
     * anything else never deletes it. Always empty for a source config, whose mistakes refuse the build.
     */
    val unreadReports: Map<String, UnreadReport> = emptyMap(),
    /**
     * The workflows made from templates a **stored** config holds that could not be read, by workflow id (issue
     * #1120): left out of [workflows], reported by the loader, and written back as stored ([UnreadWorkflow]). Always
     * empty for a source config.
     */
    val unreadWorkflows: Map<String, UnreadWorkflow> = emptyMap(),
    /**
     * The types a **stored** config declares that one of its own traits' generated types replaces, by qualified name
     * (issue #1542): a `schemaDef` named as a trait's entry type, or as an inline trait's data type. The trait's type
     * stands, the loader reports the declared one, and it is written back as stored ([ShadowedType]), so an edit of
     * anything else never deletes it. Always empty for a source config, whose mistakes refuse the build.
     */
    val shadowedTypes: Map<String, ShadowedType> = emptyMap(),
    /**
     * The form-fact rules a **stored** workflow declares for a status a search keyword now sets, by workflow id
     * (issue #1596): the cfacts, `kdr:needsReview` so far. A workflow said Needs Review that way until the `review`
     * keyword became the one way to; such a workflow loads without the rule, and the loader reports it. The rule is not
     * kept: the next write of the config leaves it out. A form needs review again only where a task carries the
     * keyword -- an approval task does without saying so; a workflow with neither no longer sets the status. Always
     * empty for a source config, whose rule refuses the build.
     */
    val droppedSingletons: Map<String, List<String>> = emptyMap(),
    /**
     * The default parameters this config declares for its client's workflows, by workflow id (issue #1386): what a
     * workflow runs with -- its time windows, for now -- until the client, or a sandbox of it, sets its own on the
     * client's page. **Source code only**: a scope's values in the database are its own, in force at once and never
     * published, so a stored configuration holds no defaults (see `GedraConfigBuilder.workflowParams`).
     */
    val workflowParams: Map<String, WfParams> = emptyMap(),
    /**
     * The file refs this config declares (issue #1153): its client's named files, each a pointer to bytes kept
     * elsewhere. A list, not a map by id: a row edited by hand to hold one id twice still reassembles, the load says
     * so and leaves the second out, and a write stores the first -- costing the duplicate and not the configuration.
     */
    val fileRefs: List<FileRefDef> = emptyList(),
    /**
     * The counters this config declares (issue #1849): what numbers its client's counter fields. A list rather than a
     * map by id, as [fileRefs] is, so a row edited by hand to hold one id twice still reassembles and the load says so.
     */
    val counters: List<CounterDef> = emptyList(),
    /**
     * The ftypes this config declares (issue #1902): the kinds of form its client has. A list rather than a map by
     * id, as [counters] is.
     */
    val ftypes: List<FTypeDef> = emptyList(),
    /**
     * The listing-wide settings this config declares for its client (issue #1599), when it declares them: how its
     * forms listing draws each row's workflows, for now. At most one, as [client] is. What the client runs with is
     * resolved across its configs, stored over code (`GedraConfigCollector.listingFor`).
     */
    val listing: ListingDef? = null,
    /**
     * Where this config came from (issue #839): declared in source code, or read back from the database. A
     * problem found in a stored config is judged under its own, forgiving check mode, since a boot refused over
     * stored data leaves nothing with which to repair it.
     */
    val origin: GedraConfigOrigin = GedraConfigOrigin.source,
    /**
     * The template this config was cloned from (issue #945), or null for a config authored as itself.
     *
     * A client that extends another (`ClientDef.extendsFromClientId`) gets a copy of each of that client's
     * **source** configs, filed under its own id with what it redefines taken out. The copy keeps the template's
     * namespace -- the template still owns it, so its types are not renamed -- and this says where it came from:
     * the namespace claim, the overlay precedence, and the stored-config readers all need to tell a copy from the
     * client's own configuration. See `ClientExtension`.
     */
    val inheritedFrom: String? = null,
    /**
     * The root a **global** config contributes to when it is not its component's own (issue #950) -- the explicit,
     * per-config opt-in that lets a component extend another owner's root, `kdr` included. Null for the ordinary
     * case, and always for a client's config, whose namespace is its client's (#949).
     */
    val contributesTo: String? = null,
    /**
     * What this stored config's entries marked `"overrides": "code"` hold (issue #1634): the definitions that stand
     * over the code layer's of the same key -- the template's copies, the client's own code, a sandbox's code -- which
     * are then cut out of it ([cutBy]). Read off the stored entries as the config is reassembled; none for a config
     * declared in code, or a stored one that marks nothing.
     */
    val overridesCode: ConfigKeys = ConfigKeys.none,
    /**
     * The entries this stored config holds as overlays of its code (issue #1657), each as stored ([CodeOverlay]): an
     * applied one's merged definition is in [workflows] or [defs] and marked in [overridesCode], as a whole override's
     * is; one that could not be read over the code is in neither, and the code's runs. A write stores each as it is
     * here, never what it merged into. None for a config declared in code.
     */
    val codeOverlays: List<CodeOverlay> = emptyList(),
) {
    /** Whether this config was read back from the database rather than declared in source code. */
    val isStored: Boolean get() = origin == GedraConfigOrigin.stored

    /**
     * Whether this config is a client's own stored configuration, read back as itself: stored, and not a template's copy
     * filed under the client with a stored client's origin.
     */
    val isStoredHere: Boolean get() = isStored && inheritedFrom == null

    /**
     * Whether this stored config turns its client's sandbox on by an overlay of the client's definition in code (issue
     * #1677): one that read over the code, setting `sandbox`. The code's own flag is on the definition, as ever.
     */
    val overlayAsksForSandbox: Boolean
        get() = codeOverlays.any { it.slot == CCT.clientDef && it.applied && it.entry[CLD.sandbox] == true }

    /**
     * What tells this config apart from every other a node holds (issue #1646): its id, and for one [isStoredHere] that it
     * is stored. A config's id has no origin in it, so a stored bundle named like a code bundle -- `base` over the code's
     * `base`, `from_starterKit_base` over that copy, the bundle an override of their entries lives in -- shares the code's
     * id, and the two are held side by side, each as itself.
     */
    val configKey: String get() = if (isStoredHere) "${gedraId.fullId}$storedKeySuffix" else gedraId.fullId

    /**
     * This config with the fields named changed and every other as it is: for a caller rebuilding a config to change
     * a few of its parts -- a copy cut to what another stands over ([cutBy]) -- so no field it does not mention is lost.
     */
    fun copy(
        gedraId: GedraId = this.gedraId,
        traits: Map<String, GedraTrait> = this.traits,
        stateTraits: Map<String, GedraTrait> = this.stateTraits,
        configTraits: Map<String, GedraConfigTrait> = this.configTraits,
        defs: Map<String, Any?> = this.defs,
        client: ClientDef? = this.client,
        customers: List<CustomerDef> = this.customers,
        cfacts: List<CFactDef> = this.cfacts,
        fragments: List<FragmentSource> = this.fragments,
        uiBlocks: List<UiBlockSource> = this.uiBlocks,
        workflows: Map<String, WfDef> = this.workflows,
        usages: List<ClientTraitUsage> = this.usages,
        reports: Map<String, ClientReport> = this.reports,
        workflowParams: Map<String, WfParams> = this.workflowParams,
        fileRefs: List<FileRefDef> = this.fileRefs,
        counters: List<CounterDef> = this.counters,
        ftypes: List<FTypeDef> = this.ftypes,
        listing: ListingDef? = this.listing,
        origin: GedraConfigOrigin = this.origin,
        inheritedFrom: String? = this.inheritedFrom,
        overridesCode: ConfigKeys = this.overridesCode,
    ): GedraConfig = GedraConfig(
        gedraId = gedraId, namespace = namespace, traits = traits, stateTraits = stateTraits, configTraits = configTraits,
        defs = defs, client = client, customers = customers, cfacts = cfacts, fragments = fragments, uiBlocks = uiBlocks,
        workflows = workflows, usages = usages, reports = reports, unreadReports = unreadReports,
        unreadWorkflows = unreadWorkflows, shadowedTypes = shadowedTypes, workflowParams = workflowParams,
        fileRefs = fileRefs, counters = counters, ftypes = ftypes, listing = listing, origin = origin,
        inheritedFrom = inheritedFrom, contributesTo = contributesTo, overridesCode = overridesCode, codeOverlays = codeOverlays,
    )

    /**
     * The code-explicit name this config is addressed by, which is also its id's base.
     *
     * Unique within a client, **not** across them — see the note on the client segment above. Index configs
     * by [gedraId] rather than by this.
     */
    val name: String get() = gedraId.baseId

    override fun toString(): String = gedraId.fullId
}

/** What a [GedraConfig.configKey] adds to the id of a config stored as itself. */
private const val storedKeySuffix = "@stored"

/**
 * Builds a [GedraConfig]. Extends [SchTypesBuilder], so a config can declare ordinary types beside its
 * traits — which is how a trait references a shared data shape instead of inlining one.
 */
class GedraConfigBuilder(
    cxt: KdrCxtBase,
    namespace: String,
    /** This config's name and client, so a contribution can say where it came from; see [fragmentOverlay]. */
    private val configName: String = "",
    private val configClient: String? = null,
    /** Where the config comes from, stamped on its overlays so a stored one is applied after a source one. */
    private val loadedFrom: GedraConfigOrigin = GedraConfigOrigin.source,
) : SchTypesBuilder(cxt, namespace) {
    @Suppress("MemberVisibilityCanBePrivate")
    val traits: MutableMap<String, GedraTrait> = LinkedHashMap()

    /**
     * The **state** traits declared in this block (issue #597); see [stateTrait]. Kept apart from [traits] so
     * every existing consumer of data traits -- the entry / edit unions, the patch keying -- sees data traits
     * only and cannot be reached by a state trait, while the two still share one id space (a state trait
     * id may not collide with a data trait id; [checkTraitIsNew] scans both).
     */
    @Suppress("MemberVisibilityCanBePrivate")
    val stateTraits: MutableMap<String, GedraTrait> = LinkedHashMap()

    /**
     * The **config** traits declared in this block (issue #316); see [configTrait]. Apart from [traits] and
     * [stateTraits] so no data consumer reaches one, while all three share one id space
     * ([checkTraitIsNew] scans them together).
     */
    @Suppress("MemberVisibilityCanBePrivate")
    val configTraits: MutableMap<String, GedraConfigTrait> = LinkedHashMap()

    /** The fragment overlays declared in this block; see [fragmentOverlay]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val fragments: MutableList<FragmentSource> = mutableListOf()

    /**
     * Overlays some of [fileId]'s copy for this config's client (issue #456) -- see [GedraConfig.fragments].
     *
     * Name only the keys being changed. An overlay listing everything is one that stops matching the base the
     * first time the base gains a key, and nothing fails when it does: the frontend simply receives the
     * default wording for whatever the overlay never mentioned.
     *
     * The layer is stamped with this config's client and id, so a fragment report can say *which* config set a
     * value rather than only that something did.
     *
     * **An overlay needs a base, which only a component declares.** A key no base declares is an orphan (reported,
     * and refused by a config write's trial), and an overlay of a file no component declares has no base at all:
     * its keys still resolve when pulled, but the fragment check reports the file as declared but absent and never
     * checks the overlay's own content. So a client has no fragment file of its own today; this rewords shipped copy --
     * but for a page of its own, a key it adds to the `home` file's page documents (issue #1796), which is no orphan.
     */
    fun fragmentOverlay(fileId: String, build: FragmentMapBuilder.() -> Unit) {
        fragments.add(
            fragmentInline(fileId, origin = configOrigin(), client = configClient, build = build).stampedByConfig(),
        )
    }

    /**
     * A fragment overlay from a **pre-built** content map (issue #613) -- how reassembly restores one stored on
     * a config row, where the content is already `namespace -> key -> value` and there is no builder block to
     * run. The stamp (this config's client and origin) is applied here, as it is for the authored form.
     */
    fun fragmentOverlay(fileId: String, content: Map<String, Map<String, String>>) {
        fragments.add(
            FragmentSource(
                fileId, isOverlay = true, client = configClient, origin = configOrigin(),
                configName = stampName, stored = isStored, load = { content },
            ),
        )
    }

    /** How a contribution from this config identifies itself in a report. */
    private fun configOrigin(): String = if (configName.isEmpty()) "a Gedra config" else "config '$configName'"

    /** The name stamped on this config's layers (issue #916); null for an unnamed config. */
    private val stampName: String? get() = configName.ifEmpty { null }

    private val isStored: Boolean get() = loadedFrom == GedraConfigOrigin.stored

    /** [this] layer stamped with the config's name and origin (issue #916), which the DSL builders do not take. */
    private fun FragmentSource.stampedByConfig(): FragmentSource = refiled(configName = stampName, stored = isStored)

    private fun UiBlockSource.stampedByConfig(): UiBlockSource = refiled(configName = stampName, stored = isStored)

    /** The UiBlock overlays declared in this block; see [uiBlockOverlay]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val uiBlocks: MutableList<UiBlockSource> = mutableListOf()

    /**
     * Overlays part of [blockId] for this config's client (issue #457) -- see [GedraConfig.uiBlocks].
     *
     * Name only what is being changed. Items are matched by the primary key the base declared, so an item here
     * carrying that key changes the base's item rather than adding a second one, and an item carrying a key
     * the base does not have is a new item -- which must state its own `displayOrder`, since only this config
     * knows where it belongs.
     */
    fun uiBlockOverlay(blockId: String, build: UiBlockBuilder.() -> Unit) {
        uiBlocks.add(uiBlockOverlay(blockId, origin = configOrigin(), client = configClient, build = build).stampedByConfig())
    }

    /** A UiBlock overlay from a **pre-built** content map (issue #613) -- how reassembly restores a stored one. */
    fun uiBlockOverlay(blockId: String, content: Map<String, Any?>) {
        uiBlocks.add(
            UiBlockSource(
                blockId, isOverlay = true, client = configClient, origin = configOrigin(), content = content,
                configName = stampName, stored = isStored,
            ),
        )
    }

    /** The file refs declared in this block (issue #1153); see [fileRef]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val fileRefs: MutableList<FileRefDef> = mutableListOf()

    /**
     * Declares a file ref whose bytes are in the file store under [hash] (issue #1153) -- see [GedraConfig.fileRefs].
     * What an upload writes, and how a stored one is restored; **not for source configuration**, since a hash names
     * bytes in one deployment's store and a source config runs on every machine (the load reports one and drops it).
     */
    fun fileRef(refId: String, hash: String, description: String? = null) {
        fileRefs.add(FileRefDef(refId, FREF.sourceStore, hash, description, configName = stampName, stored = isStored))
    }

    /**
     * Declares a file ref whose bytes are a **local file** (issue #1154): `fileRef("logo", "The logo.") { local("brand",
     * "acme/logo.png") }` names the file `acme/logo.png` under the root a deployment declared as `brand`. The form
     * for source configuration -- nothing is uploaded, and the file is read where it is.
     */
    fun fileRef(refId: String, description: String? = null, build: FileRefBuilder.() -> Unit) {
        val built = FileRefBuilder().apply(build)
        val (root, path) = built.local ?: throw KdrException.mkConv(
            "File ref '$refId' names no file: say where it is, with local(root, path) or clientLocal(root, path).",
        )
        fileRefs.add(
            FileRefDef(refId, built.source, hash = null, description, configName = stampName, stored = isStored, root = root, path = path),
        )
    }

    /** A file ref from its stored entry, stamped with this config's name and origin; see [FileRefDef.fromEntry]. */
    fun fileRefFromMap(entry: Map<String, Any?>) {
        fileRefs.add(FileRefDef.fromEntry(entry, configName = stampName, stored = isStored))
    }

    /** The counters declared in this block (issue #1849); see [counter]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val counters: MutableList<CounterDef> = mutableListOf()

    /**
     * Declares a counter (issue #1849) -- see [GedraConfig.counters]: ids [prefix] (a template over the day) and then a
     * count padded to [digits], the count starting again at 1 each day when [reset] is `daily`. [issue] is when a page
     * asks for an id: as a form opens, or -- `onSave` -- left to the server when the form is saved (issue #1852).
     */
    fun counter(
        counterId: String,
        prefix: String,
        digits: Int = CTR.defaultDigits,
        reset: String = CTR.resetNever,
        description: String? = null,
        issue: String = CTR.issueOnOpen,
    ) {
        counters.add(
            CounterDef(
                counterId, prefix, digits, reset, description = description, issue = issue, configName = stampName, stored = isStored,
            ),
        )
    }

    /** A counter from its stored entry, stamped with this config's name and origin; see [CounterDef.fromEntry]. */
    fun counterFromMap(entry: Map<String, Any?>) {
        counters.add(CounterDef.fromEntry(entry, configName = stampName, stored = isStored))
    }

    /** The ftypes declared in this block (issue #1902); see [ftype]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val ftypes: MutableList<FTypeDef> = mutableListOf()

    /**
     * Declares an ftype (issue #1902) -- see [GedraConfig.ftypes]: a kind of form called [label], the traits it
     * collects named in [build], who may set a form to it ([setWhen], a cfact expression over the writer's facts; anyone
     * who may write the form when null), and whether a form may leave it ([mayLeave]).
     */
    fun ftype(
        ftypeId: String,
        label: String,
        description: String? = null,
        setWhen: String? = null,
        mayLeave: Boolean = false,
        build: FTypeBuilder.() -> Unit = {},
    ) {
        val traits = FTypeBuilder().apply(build).traits.toList()
        ftypes.add(
            FTypeDef(ftypeId, label, description, traits, setWhen, mayLeave, configName = stampName, stored = isStored),
        )
    }

    /** An ftype from its stored entry, stamped with this config's name and origin; see [FTypeDef.fromEntry]. */
    fun ftypeFromMap(entry: Map<String, Any?>) {
        ftypes.add(FTypeDef.fromEntry(entry, configName = stampName, stored = isStored))
    }

    /** The client this config defines, if it declared one; see [defineClient]. */
    var clientDef: ClientDef? = null
        private set

    /** The customers this config declares (issue #1107); see [defineCustomer]. */
    val customers: MutableList<CustomerDef> = mutableListOf()

    /**
     * Declares a customer (issue #1107): who owns a set of clients, and the prefix of their ids. Only the platform
     * declares one, so it is for a source component or `hub`'s stored configuration; a stored config of any other
     * client declaring one is refused. One config declaring a customer twice throws here, as a second client does.
     */
    fun defineCustomer(def: CustomerDef) {
        if (customers.any { it.customerId == def.customerId }) {
            throw KdrException.mkConv("This config already declares the customer '${def.customerId}'.")
        }
        customers.add(def)
    }

    /** The workflows declared in this block; see [workflow]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val workflows: MutableMap<String, WfDef> = LinkedHashMap()

    /** The named reports declared in this block (issue #979); see [report]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val reports: MutableMap<String, ClientReport> = LinkedHashMap()

    /** Declares a named report (issue #979), built through the same JSON form and parser a stored one is. */
    fun report(reportId: String, label: String, build: ReportBuilder.() -> Unit) {
        reportFromMap(ReportBuilder(reportId, label).apply(build).build())
    }

    /**
     * Declares a report from its JSON form -- a stored row, or a builder's output -- validated against the definition
     * schema. A report id declared twice in one config is refused, as a workflow id is: the second would silently
     * replace the first.
     */
    fun reportFromMap(raw: Map<String, Any?>) {
        val report = parseClientReport(cxt, raw)
        if (report.reportId in reports) {
            throw KdrException.mkConv(
                "Report '${report.reportId}' is declared twice in one config. A report id names one definition within " +
                    "its client.",
            )
        }
        reports[report.reportId] = report
    }

    /** The stored report definitions that could not be read (issue #979); see [storedReportFromMap]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val unreadReports: MutableMap<String, UnreadReport> = LinkedHashMap()

    /**
     * [reportFromMap] for a definition read back from a **stored** row under [slotKey]: one that does not parse is
     * kept in [unreadReports] as stored rather than thrown, so it costs only itself (see `GedraConfig.unreadReports`).
     */
    fun storedReportFromMap(raw: Map<String, Any?>, slotKey: String?) {
        val key = slotKey?.ifEmpty { null } ?: raw[RDEF.reportId].toOptStr()?.ifEmpty { null }
            ?: "(report ${reports.size + unreadReports.size + 1})"
        when (val parsed = clientReportResult(cxt, raw)) {
            is Parsed.Ok -> if (parsed.value.reportId in reports) {
                unreadReports[key] = UnreadReport(key, raw, "it is declared twice in one config")
            } else {
                reports[parsed.value.reportId] = parsed.value
            }
            is Parsed.Failed -> unreadReports[key] = UnreadReport(key, raw, parsed.problems.joinToString("; ") { it.message })
        }
    }

    /** The trait-usage rules declared in this block; see [traitUsage]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val usages: MutableList<ClientTraitUsage> = mutableListOf()

    /**
     * Declares how [traitId] presents in a listing (issue #537): a [display] string-script expression
     * evaluated against the trait's data, a [label] column header, and optionally a value [kind]. The client owns
     * this, and it is the first thing a client's config changes about a page other than its own form. With no [kind],
     * a lone `${'$'}{field}` display is searched as its field's schema says (issue #1508), and a computed one as text.
     *
     * A usage is also **searchable** (issue #538): the forms-list gets a parameter per usage -- an exact one
     * for a `string`, a `>=`/`<=` pair for a `number` or `date`. [substring] adds a contains parameter beside
     * the exact one for a `string` kind (ignored otherwise).
     *
     * [presentation] is how the cell reads (issue #1323): a string script over the trait's data, with the column's
     * value as `value`, evaluated where the listing is drawn -- `${'$'}{currency(value, "USD")}`. The column still
     * sorts and searches by its value.
     *
     * [columnId] names the column when the trait already has one (issue #1490); see [ClientTraitUsage.columnId].
     */
    fun traitUsage(
        traitId: String,
        label: String,
        display: String,
        kind: UsageKind? = null,
        substring: Boolean = false,
        presentation: String? = null,
        columnId: String? = null,
        width: ColumnWidth? = null,
    ) {
        usages.add(ClientTraitUsage(traitId, label, display, kind, substring, presentation, columnId, width))
    }

    /**
     * Where a workflow made from a template finds it (issue #1120): the deployment's templates, set by whatever reads
     * stored configuration. Null where none can be found -- a config built in source -- and a workflow naming a
     * template is then refused.
     */
    var workflowTemplates: WfTemplateLookup? = null

    /**
     * Whether a workflow made from a template that does not read is kept as unread ([unreadWorkflows]) rather than
     * refused, given its stored definition (issue #1120): true for what a load reads, and for what a write carries
     * unchanged; false for anything else, so a write is refused for an overlay it adds or changes.
     */
    var keepUnreadWorkflow: (Map<String, Any?>) -> Boolean = { false }

    /** What [overridesCode] named, read against what the config declares once it is built. */
    private val overCodeNames = LinkedHashSet<String>()
    private var overCodeColumns = false

    /**
     * Marks the definitions named [names] -- each a trait, type, cfact, workflow, report, or file ref, by its id or
     * name -- and with [columns] the columns of the forms list, as standing over the client's code (issue #1634): what a
     * stored entry says with `"overrides": "code"`, and what the write stores it as. Only a stored config's mark is
     * read, and only one naming something its client's code declares: the load says what is wrong with any other.
     */
    fun overridesCode(vararg names: String, columns: Boolean = false) {
        overCodeNames.addAll(names)
        if (columns) overCodeColumns = true
    }

    /** What [overridesCode] marks of the config [built], by the keys `ConfigKeys` states. */
    internal fun overCodeKeys(built: GedraConfig): ConfigKeys {
        if (overCodeNames.isEmpty() && !overCodeColumns) return ConfigKeys.none
        val traits = built.traits.filterKeys { it in overCodeNames }
        val generated = traits.values.flatMap { listOf(it.typeName, qualifyTypeName(traitDataTypeName(it.typeName), built.namespace)) }
        val named = overCodeNames.map { qualifyTypeName(it, built.namespace) }
        return ConfigKeys(
            traits = traits.keys,
            types = built.defs.keys.filter { it in generated || it in named }.toSet(),
            cfacts = built.cfacts.map { it.name }.filter { it in overCodeNames }.toSet(),
            workflows = built.workflows.filterKeys { it in overCodeNames }.mapValues { it.value.entry },
            usages = overCodeColumns && built.usages.isNotEmpty(),
            reports = built.reports.keys.filter { it in overCodeNames }.toSet(),
            fileRefs = built.fileRefs.map { it.refId }.filter { it in overCodeNames }.toSet(),
            counters = built.counters.map { it.counterId }.filter { it in overCodeNames }.toSet(),
            ftypes = built.ftypes.map { it.ftypeId }.filter { it in overCodeNames }.toSet(),
        )
    }

    /** The entries this stored config holds as overlays of its code, as stored (issue #1657); see [GedraConfig.codeOverlays]. */
    val codeOverlays: MutableList<CodeOverlay> = mutableListOf()

    /** The workflows made from templates this stored config holds that do not read; see [keepUnreadWorkflow]. */
    val unreadWorkflows: MutableMap<String, UnreadWorkflow> = LinkedHashMap()

    /** The default parameters declared in this block, by workflow id; see [workflowParams]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val workflowParams: MutableMap<String, WfParams> = LinkedHashMap()

    /**
     * Declares the default parameters of this client's workflow [workflowId] (issue #1386) -- its time windows, and
     * whether it starts turned on (issue #1635) -- which the client runs until it, or a sandbox of it, sets its own on the
     * client's page. A workflow's own
     * values are set per scope, in force at once and kept in the database; these sit below them, so a client declared
     * in source code says when its workflows run without anyone editing the database.
     *
     * **Source code only**, as `staticConfig` is: a stored configuration cannot hold defaults, since what the
     * database holds is a scope's own values, never published. Nor can a global configuration -- a template has no
     * windows -- or a sandbox's overlay, since a sandbox follows its client's. Each refusal is a mistake in the code
     * declaring it, and is said here; whether the workflow is one of the client's normal workflows is checked where
     * the client's workflows are, at boot.
     */
    fun workflowParams(workflowId: String, build: WfParamsBuilder.() -> Unit) {
        val where = "Default parameters for workflow '$workflowId'"
        if (isStored) throw KdrException.mkConv("$where are declared only in code; a stored configuration cannot hold them.")
        val client = configClient
            ?: throw KdrException.mkConv("$where cannot be declared in a global configuration: a template has no windows.")
        sandboxParentOf(client)?.let {
            throw KdrException.mkConv("$where cannot be declared for the sandbox '$client': a sandbox follows its client's, '$it'.")
        }
        if (workflowId in workflowParams) throw KdrException.mkConv("$where are declared twice in one config.")
        workflowParams[workflowId] = WfParamsBuilder(workflowId).apply(build).build()
    }

    /**
     * Declares a workflow in source (issue #533). The builder writes the definition's **JSON**, which then
     * takes the same path a definition from data does -- [workflowFromMap] -- so source and data cannot
     * come to be read differently. The id's client scope is this config's, as a cfact's is.
     */
    fun workflow(workflowId: String, entry: WfEntry, build: WfDefBuilder.() -> Unit) {
        workflowFromMap(WfDefBuilder(workflowId, entry).apply(build).build())
    }

    /**
     * Declares a workflow from its JSON form -- a row, a form, a generated blob -- validated against the
     * definition schema with the string-encoded forms coerced on the way in (`"required": "true"`,
     * `"order": "a,b"`). This is the one path into the model; [workflow] is a convenience over it.
     */
    fun workflowFromMap(raw: Map<String, Any?>) {
        val def = raw[WFD.fromTemplate].toOptStr()?.let { templateId ->
            // Made from a template (issue #1120): what is stored is an overlay, read over the template as it is now.
            val id = raw[WFD.workflowId].toOptStr() ?: "(workflow ${workflows.size + unreadWorkflows.size + 1})"
            try {
                val template = workflowTemplates?.template(templateId) ?: throw KdrException.mkConv(
                    "Workflow '$id' is made from template '$templateId', which this deployment does not declare.",
                )
                expandWorkflowTemplate(cxt, template, raw)
            } catch (e: KdrException) {
                if (!keepUnreadWorkflow(raw)) throw e
                unreadWorkflows[id] = UnreadWorkflow(id, raw, e.message ?: "it does not read")
                return
            }
        } ?: parseWfDef(cxt, raw)
        workflows[def.workflowId]?.let {
            throw KdrException.mkConv(
                "Workflow '${def.workflowId}' is declared twice in one config. A workflow id identifies one " +
                    "definition within its client.",
            )
        }
        workflows[def.workflowId] = def
    }

    /** The cfacts declared in this block; see [cfact]. */
    @Suppress("MemberVisibilityCanBePrivate")
    val cfacts: MutableList<CFactDef> = mutableListOf()

    /**
     * Declares a cfact this config's client may write in an expression (issue #455) -- see
     * [GedraConfig.cfacts] for why a config declares a name without producing it.
     *
     * [description] says what makes the cfact **true**, not what it means: whoever writes the expression is
     * trying to predict when it fires.
     *
     * Collisions are settled where the registry is built rather than here, because that is the first moment
     * holding every contributor: a name is unique across components *and* every config of one client, and no
     * single config can see enough to say so.
     *
     * [userLabel] has the cfact given by that user label (issue #2076, `CFactDef.userLabel`): present while the caller
     * holds it, so any rule over the request's facts can test a label. The client has to suggest the label.
     *
     * [scope] is the cfact's cscope, what it is about (issue #2088, `CFactDef.scope`): what may give it, and which tests can see it.
     */
    fun cfact(
        name: String,
        group: String,
        description: String,
        toFrontend: Boolean = false,
        userLabel: String? = null,
        scope: CScope,
    ) {
        cfacts.add(CFactDef(name, group, description, toFrontend, userLabel, scope))
    }

    /**
     * Declares the client this config defines (issue #343).
     *
     * Takes a built [ClientDef] rather than repeating its thirteen attributes as parameters. The two would
     * have to be kept in step by hand, and a definition loaded from data arrives as an object anyway -- so
     * this is the same call the data path will make.
     *
     * Named `defineClient` rather than `client` because `gedraConfig`'s own `client` parameter -- the owner
     * this config is filed under -- is in scope inside the block, and two different meanings of one word,
     * one a string and one a call, is a needless thing to have to resolve while reading.
     *
     * Declaring a second one throws immediately rather than being collected as a config-set problem: two
     * clients in one bundle is an authoring mistake with no coherent reading, where the checks in
     * `GedraConfigCollector` are about how separately-authored bundles fit together.
     */
    fun defineClient(def: ClientDef) {
        // Only a sandbox id holds a colon, and a sandbox is made by the system from its parent (issue #927), so a
        // definition naming one is refused here, where every authored client definition -- source, stored or
        // imported -- is declared.
        if (SBX.roleSep in def.clientId) {
            throw KdrException.mkConv(
                "Client id '${def.clientId}' holds a colon, which only a sandbox id does, and a sandbox is made " +
                    "by the system from its parent rather than defined.",
            )
        }
        clientDef?.let {
            throw KdrException.mkConv(
                "This config already defines the client '${it.clientId}' and cannot also define " +
                    "'${def.clientId}'. A config's id carries exactly one client, so a second definition " +
                    "would have nowhere to be filed.",
            )
        }
        clientDef = def
    }

    /** The listing-wide settings this config declares, if it declared them; see [listing]. */
    var listingDef: ListingDef? = null
        private set

    /**
     * Declares the client's listing-wide settings (issue #1599): how its forms listing draws each row's workflows, for
     * now. At most one per config, as a client definition is, so a second throws.
     */
    fun listing(def: ListingDef) {
        if (listingDef != null) {
            throw KdrException.mkConv("This config already declares its listing settings, and a config holds them once.")
        }
        listingDef = def
    }

    /**
     * The types a trait's generated type replaced (issue #1542); see `GedraConfig.shadowedTypes`. Recorded by
     * [generatingTypes] rather than refused, so a stored config costs only the declared type.
     */
    @Suppress("MemberVisibilityCanBePrivate")
    val shadowedTypes: MutableMap<String, ShadowedType> = LinkedHashMap()

    /** The keyword statuses dropped from stored workflows' form-fact rules (issue #1596); see `GedraConfig.droppedSingletons`. */
    val droppedSingletons: MutableMap<String, List<String>> = LinkedHashMap()

    /** Each type a trait generated, as generated -- for [replacedGeneratedTypes] to tell one a later `type` replaced. */
    private val generatedTypes: MutableMap<String, Any?> = LinkedHashMap()

    /**
     * Runs [generate], a trait declaration for [traitId], noting the types it puts in `defs` (issue #1542): its entry
     * type and, written inline, its data type. A type of that name already declared is replaced, as it always was, and
     * kept in [shadowedTypes] for the loader to report rather than lost without a word.
     */
    private fun <T> generatingTypes(traitId: String, generate: () -> T): T {
        val prior = LinkedHashMap(defs)
        val result = generate()
        for ((name, body) in defs) {
            if (prior[name] === body) continue
            prior[name]?.let { shadowedTypes[name] = ShadowedType(name, it.toJsonMapOrEmpty(), traitId) }
            generatedTypes[name] = body
        }
        return result
    }

    /**
     * The generated types a `type` declared after their trait replaced (issue #1542), by name: what is in `defs` under
     * the name is no longer what the trait generated. Only source code declares in that order -- a stored config's
     * types are declared before its traits -- so the build refuses it.
     */
    fun replacedGeneratedTypes(): Set<String> = generatedTypes.filter { (name, body) -> defs[name] !== body }.keys

    /**
     * Declares a trait whose data shape is written here — the everyday form.
     *
     * [typeName] is given rather than derived from [traitId] on purpose. The two serve different readers: a
     * trait id is a key that appears in stored data forever, while a type name appears in `$defs`, in `$ref`s
     * and in exports. Deriving one from the other would tie a schema artifact to a storage key and make
     * renaming either a migration of the other.
     */
    fun trait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraDataType>,
        description: String? = null,
        /** False for a global trait no group takes in; see [GedraTrait.joinsGroups]. */
        joinsGroups: Boolean = true,
        /** When an entry of the trait may be written, as a cfact expression (issue #2065); see [GedraTrait.writeWhen]. */
        writeWhen: String? = null,
        /** What a person is told when [writeWhen] does not hold; see [GedraTrait.writeMessage]. */
        writeMessage: String? = null,
        /** Who may be given an entry of the trait, as a cfact expression (issue #2077); see [GedraTrait.readWhen]. */
        readWhen: String? = null,
        dataSchema: SchTypeBuilder.() -> Unit,
    ) {
        // Checked before anything is built, so a duplicate is refused rather than half-declared, and recorded
        // afterward, because the trait cannot be described until its data schema exists.
        val qualified = qualifyTypeName(typeName, namespace)
        checkTraitIsNew(qualified, traitId)
        val built = generatingTypes(traitId) { traitEntry(typeName, traitId, appliesTo, description, dataSchema) }
        traits[traitId] = GedraTrait(
            traitId, qualified, appliesTo, built, joinsGroups = joinsGroups, writeWhen = writeWhen, writeMessage = writeMessage,
            readWhen = readWhen,
        )
    }

    /**
     * Declares a trait whose data shape is a type declared elsewhere — the same thing as passing
     * `{ ref(dataType) }`, spelled so that the two authoring styles are equally visible to somebody reading
     * the DSL rather than its documentation.
     */
    fun trait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraDataType>,
        dataType: String,
        description: String? = null,
        writeWhen: String? = null,
        writeMessage: String? = null,
        readWhen: String? = null,
    ) {
        trait(typeName, traitId, appliesTo, description, writeWhen = writeWhen, writeMessage = writeMessage, readWhen = readWhen) {
            ref(dataType)
        }
    }

    /**
     * Declares a **state** trait (issue #597) -- the same machinery as [trait] (one entry type, keyed on
     * [GE.traitId], with its data type's `g-primaryKey` and the stored envelope), so a keyed state trait (`[<workflowId>]`,
     * `[<year>]`) and an unkeyed form-singleton fall out of the existing keying exactly as a data trait's do. It
     * differs in two ways only: it carries a [StateTraitClass] ([stateClass], required), and it is filed under
     * [stateTraits] so it manufactures a *state* union rather than being mixed into a gedra kind's data union.
     * [appliesTo] still names the parent gedra kinds whose state this is.
     */
    fun stateTrait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraDataType>,
        stateClass: StateTraitClass,
        description: String? = null,
        dataSchema: SchTypeBuilder.() -> Unit,
    ) {
        val qualified = qualifyTypeName(typeName, namespace)
        checkTraitIsNew(qualified, traitId)
        val built = generatingTypes(traitId) { traitEntry(typeName, traitId, appliesTo, description, dataSchema) }
        stateTraits[traitId] = GedraTrait(traitId, qualified, appliesTo, built, stateClass = stateClass)
    }

    /** A state trait whose data shape is a type declared elsewhere -- see [stateTrait] and the [trait] ref form. */
    fun stateTrait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraDataType>,
        stateClass: StateTraitClass,
        dataType: String,
        description: String? = null,
    ) {
        stateTrait(typeName, traitId, appliesTo, stateClass, description) { ref(dataType) }
    }

    /**
     * Declares a **config** trait (issue #316) -- the same machinery as [trait] (one entry type keyed on
     * [GE.traitId], with its data type's `g-primaryKey` and the stored envelope), bound to config kinds and filed under
     * [configTraits] so the data unions never see it. See [GedraConfigTrait] for why it is a sibling of
     * [trait] rather than a widening of it.
     */
    fun configTrait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraConfigType>,
        description: String? = null,
        dataSchema: SchTypeBuilder.() -> Unit,
    ) {
        val qualified = qualifyTypeName(typeName, namespace)
        checkTraitIsNew(qualified, traitId)
        val built = generatingTypes(traitId) { configTraitEntry(typeName, traitId, appliesTo, description, dataSchema) }
        configTraits[traitId] = GedraConfigTrait(traitId, qualified, appliesTo, built)
    }

    /** A config trait whose data shape is a type declared elsewhere -- see [configTrait] and the [trait] ref form. */
    fun configTrait(
        typeName: String,
        traitId: String,
        appliesTo: Set<GedraConfigType>,
        dataType: String,
        description: String? = null,
    ) {
        configTrait(typeName, traitId, appliesTo, description) { ref(dataType) }
    }

    /**
     * Refuses a trait id or a generated type name this config has already used, across data, state **and**
     * config traits (issue #316 added the third, sharing the one id space and the one namespace of types).
     */
    private fun checkTraitIsNew(qualified: String, traitId: String) {
        // Config traits are checked first, so a data or state trait reusing a config trait's id or type is
        // refused too; the two scans below then cover data and state as they always have.
        configTraits[traitId]?.let {
            throw KdrException.mkConv(
                "Trait '$traitId' is declared twice in one config, as '${it.typeName}' and as '$qualified'. " +
                    "A trait id identifies one definition; two of them are either one trait declared twice " +
                    "or two concepts sharing a name.",
            )
        }
        configTraits.values.firstOrNull { it.typeName == qualified }?.let {
            throw KdrException.mkConv(
                "Traits '${it.traitId}' and '$traitId' both generate the type '$qualified'. The second " +
                    "would silently replace the first, so it is refused here instead.",
            )
        }
        (traits[traitId] ?: stateTraits[traitId])?.let {
            throw KdrException.mkConv(
                "Trait '$traitId' is declared twice in one config, as '${it.typeName}' and as '$qualified'. " +
                    "A trait id identifies one definition; two of them are either one trait declared twice " +
                    "or two concepts sharing a name.",
            )
        }
        (traits.values.asSequence() + stateTraits.values.asSequence())
            .firstOrNull { it.typeName == qualified }?.let {
                throw KdrException.mkConv(
                    "Traits '${it.traitId}' and '$traitId' both generate the type '$qualified'. The second " +
                        "would silently replace the first, so it is refused here instead.",
                )
            }
    }
}

/** Says where a file ref's file is; see [GedraConfigBuilder.fileRef]. */
class FileRefBuilder {
    /** The root and path [local] or [clientLocal] was given, or null when neither was called. */
    var local: Pair<String, String>? = null
        private set

    /** Which of the two it was: [FREF.sourceLocal] or [FREF.sourceClientLocal]. */
    var source: String = FREF.sourceLocal
        private set

    /** The file at [path] under the declared root [root], on this machine's disk. */
    fun local(root: String, path: String) {
        local = root to path
        source = FREF.sourceLocal
    }

    /**
     * The file at [path] in **the client's own directory** of the root [root], which the deployment has opened to
     * clients (issue #1164): `<root>/<clientId>/<path>`. For a template, each client built on it reads its own --
     * and, where it has no such file, the template's (issue #1180): the template's is the default, which a client
     * replaces by having its own put there. Only an absent file falls back; one that cannot be served is the client's.
     */
    fun clientLocal(root: String, path: String) {
        local = root to path
        source = FREF.sourceClientLocal
    }
}

/**
 * Declares a config bundle and its traits.
 *
 * ```kotlin
 * gedraConfig(cxt, "coreTraits", "kdr.core") {
 *     trait("NameEntry", "name", setOf(GedraDataType.formDoc)) {
 *         property("name", "What to call it.", required = true) { maxLength = 128 }
 *     }
 * }
 * ```
 *
 * [client] is the owning client, and defaults to the reserved [GID.globalClient] because a config declared in
 * code belongs to the deployment rather than to any one client. It is a parameter rather than a constant
 * because the class is the same either way — a config loaded from a client's own storage differs only in
 * this segment of its id.
 */
fun gedraConfig(
    cxt: KdrCxtBase,
    name: String,
    namespace: String,
    client: String = GID.globalClient,
    origin: GedraConfigOrigin = GedraConfigOrigin.source,
    /** The root a global config contributes to when it is not its component's own (issue #950). */
    contributesTo: String? = null,
    build: GedraConfigBuilder.() -> Unit,
): GedraConfig {
    // A config is addressed by name in code and in scripts, so the name has to be a legal identifier. The
    // base-id rules alone do not say that -- they admit a leading digit, which is fine for a minted id and
    // not for something somebody types as a variable.
    if (name.isEmpty() || !(name[0].isLetter() || name[0] == '_')) {
        throw KdrException.mkConv(
            "Config name '$name' has to start with a letter or an underscore: a config is addressed by this " +
                "name from code, so it has to be usable as a variable name.",
        )
    }
    // A sandbox owns no *stored* configuration -- it runs its parent's (issue #927) -- so nothing stored or imported
    // is filed under one. Source code may file an **overlay** under it (issue #940): a change carried for the sandbox
    // only, layered between the parent's source and its stored revisions. Every authored config is built here,
    // which makes this the one place to say so.
    // An input error: only a write or an import builds a stored config, so a request named the sandbox.
    sandboxParentOf(client)?.takeIf { origin == GedraConfigOrigin.stored }?.let { parent ->
        throw KdrException.mkInput(
            "Config '$name' cannot be stored under the sandbox '$client': a sandbox owns no stored configuration and " +
                "runs its parent's, so configuration for it is written to '$parent'.",
        )
    }
    // The name and client are handed to the builder rather than stamped onto what it produced: a contribution
    // that knows where it came from can be built complete, and nothing downstream has to rewrite it.
    val configClient = client.takeIf { it != GID.globalClient }
    val builder = GedraConfigBuilder(cxt, namespace, name, configClient, origin).apply(build)
    // A trait's generated type and a type declared under its name (issue #1542). A stored config's are kept and
    // reported by the loader (`GedraConfig.shadowedTypes`); in source code, either order is a mistake to fix.
    builder.replacedGeneratedTypes().takeIf { it.isNotEmpty() }?.let { names ->
        throw KdrException.mkConv(
            "Config '$name' declares the type(s) ${names.sorted()} after a trait that generates them, which replaces " +
                "the trait's own. Write a trait's data in the trait, or give it a type by name (`dataType`).",
        )
    }
    builder.shadowedTypes.values.firstOrNull()?.takeIf { origin == GedraConfigOrigin.source }?.let {
        throw KdrException.mkConv("Config '$name' ${it.problem()}")
    }
    val built = GedraConfig(
        // `of` validates the name as it builds the id, so a config called something a base id cannot spell is
        // refused here rather than at whatever later point first tried to address it.
        gedraId = GedraId.of(GedraConfigType.configDoc, client, name),
        namespace = namespace,
        traits = builder.traits.toMap(),
        stateTraits = builder.stateTraits.toMap(),
        configTraits = builder.configTraits.toMap(),
        defs = builder.defs.toMap(),
        client = builder.clientDef,
        customers = builder.customers.toList(),
        cfacts = builder.cfacts.toList(),
        fragments = builder.fragments.toList(),
        uiBlocks = builder.uiBlocks.toList(),
        workflows = builder.workflows.toMap(),
        usages = builder.usages.toList(),
        reports = builder.reports.toMap(),
        unreadReports = builder.unreadReports.toMap(),
        shadowedTypes = builder.shadowedTypes.toMap(),
        droppedSingletons = builder.droppedSingletons.toMap(),
        unreadWorkflows = builder.unreadWorkflows.toMap(),
        workflowParams = builder.workflowParams.toMap(),
        fileRefs = builder.fileRefs.toList(),
        counters = builder.counters.toList(),
        ftypes = builder.ftypes.toList(),
        listing = builder.listingDef,
        origin = origin,
        contributesTo = contributesTo,
        codeOverlays = builder.codeOverlays.toList(),
    )
    // What the block marks to stand over code (issue #1634), read against what it declared.
    val overCode = builder.overCodeKeys(built)
    return if (overCode.isEmpty) built else built.copy(overridesCode = overCode)
}

/**
 * A type a **stored** config declares under the name of a type one of its traits generates (issue #1542): [typeName],
 * its [schema] as stored, and the trait ([traitId]) whose generated type replaces it. A trait's generated types --
 * its entry type, and its data type when the data is written inline -- are made from the trait alone, so a
 * declaration of either does nothing. Kept, like an unread report, so the next write of the config writes it back.
 */
class ShadowedType(val typeName: String, val schema: Map<String, Any?>, val traitId: String) {
    /** What is wrong, as the rest of a sentence about the config holding it. */
    fun problem(): String =
        "declares the type '$typeName', which the trait '$traitId' generates, so the trait's own type replaces it. A " +
            "trait's types are written in the trait: its data schema, or a type it refers to by name."
}
