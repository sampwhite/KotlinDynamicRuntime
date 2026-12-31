package com.dynamicruntime.common.context

import com.dynamicruntime.common.endpoint.KdrEndpoint
import com.dynamicruntime.common.schema.SchFunctionUsage
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.collectLayouts
import com.dynamicruntime.common.schema.deliveredLayouts
import com.dynamicruntime.common.schema.withPageFunctions
import com.dynamicruntime.common.schema.withoutLayouts
import com.dynamicruntime.common.sql.KdrTable

/**
 * The read-only, compiled schema for an instance: resolved [types] (by fully
 * qualified name), the raw [defs] they were compiled from (the JSON `$defs`
 * bodies, keyed the same way), [endpoints] (keyed by [KdrEndpoint.collationKey],
 * i.e., "path:method"), and [tables] (keyed by [KdrTable.tableName]). It is built
 * once at startup by the schema service from the collected schema and published
 * into the instance config, from where [get] retrieves it. A context caches a
 * reference to it (see [KdrCxt.getGlobalSchema]) because it is fundamental to most
 * processing.
 *
 * The raw [defs] are retained alongside the compiled [types] because the
 * `/schema/endpoints` catalog serves types with their `$ref`s left intact (for the
 * client to resolve), which means walking and returning the raw JSON schema bodies
 * rather than the parsed [SchType]s.
 *
 * Tables are held here — beside types and endpoints — because a table definition is
 * "schema for data stored in a database"; the topic service reads its topic's tables
 * from here rather than owning the definitions itself.
 *
 * [layouts] and [servedDefs] are both **derived** from [defs] (issue #584), never supplied, so a store cannot be
 * built with one and not the other. [layouts] are the per-type `g-layout` presentation models, keyed by the
 * same qualified name — a friendly form joins a type to its layout by that name — and each is pruned to the
 * properties its type actually declares, so a client that narrowed a type inherits a layout that fits it.
 * They live here rather than on [SchType] because a layout varies by surface, not by validity. [servedDefs]
 * is [defs] with every `g-layout` stripped: what the catalog and the workflow view hand out, so the wire schema
 * stays documentation-grade while the layout travels out-of-band. In them, each `g-onWrite` function a page may work
 * out itself is marked so (issue #2126): the ones in [inPage], by type name. Both are lazy — computed once, on first use,
 * from a store that never changes after boot.
 *
 * Theme: #NARRW.
 */
class KdrSchemaStore(
    val types: Map<String, SchType> = emptyMap(),
    val endpoints: Map<String, KdrEndpoint> = emptyMap(),
    val tables: Map<String, KdrTable> = emptyMap(),
    val defs: Map<String, Any?> = emptyMap(),
    val inPage: Map<String, List<SchFunctionUsage>> = emptyMap(),
) {
    val layouts: Map<String, SchLayout> by lazy {
        collectLayouts(defs).mapValues { (name, layout) ->
            types[name]?.let { layout.prunedTo(it.properties.keys) } ?: layout
        }
    }

    val servedDefs: Map<String, Any?> by lazy { withPageFunctions(withoutLayouts(defs), inPage) }

    /**
     * The layouts to deliver beside a served `$defs` closure (issue #585): `{ typeName -> g-layout block }` for
     * the types in [servedClosure] that have one, in wire form. The one call both friendly surfaces make -- the
     * endpoint catalog over its `collectDefs` result, the workflow view over its `collectDefClosure` -- so the
     * two cannot differ in what a type's layout looks like on the wire. Pass the closure itself: its keys are
     * the type names, and the layouts are keyed the same way.
     */
    fun layoutsFor(servedClosure: Map<String, Any?>): Map<String, Any?> = deliveredLayouts(layouts, servedClosure.keys)

    @Suppress("ConstPropertyName")
    companion object {
        /** Instance-config key under which the compiled store is published. */
        const val key = "KdrSchemaStore"

        /** Instance-config key under which the [ClientSchemaSource] -- the schema service -- is published (issue #946). */
        const val clientSourceKey = "KdrClientSchemaSource"

        /**
         * Returns the compiled schema store from the instance config, or an empty
         * store when none has been built (e.g., a simple, non-booted context).
         */
        fun get(cxt: KdrCxt): KdrSchemaStore = cxt.instanceConfig.get(key) as? KdrSchemaStore ?: KdrSchemaStore()
    }
}

/**
 * Where a context finds the schema a client runs under (issue #946). Implemented by `SchemaService`, which holds the
 * variants, and published into the instance config under [KdrSchemaStore.clientSourceKey]; declared here so the
 * context reads it without depending on the startup layer.
 */
fun interface ClientSchemaSource {
    /**
     * [client]'s own variant, or null when it varies nothing (or there is no client). Null rather than the global
     * store, so a context falls back to the global store **it** already holds: a reload replaces the service's global
     * store, and handing back the live one would let one context read two global views at once.
     */
    fun variantFor(client: String?): KdrSchemaStore?
}
