package com.dynamicruntime.common.startup

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.KdrEndpoint
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.schema.LogSchema

/**
 * Gives each client its own copy of the endpoints that are client-shaped (issue #387).
 *
 * ### Copied, not rebuilt
 *
 * The shared endpoints are authored in one `schemaModule` that declares **types and endpoints together**, so
 * re-running that builder per client would re-declare `gedra.FormDoc` and its siblings once per client and
 * collide in the shared `$defs`. Copying avoids that, and is the stronger option on behavior besides: a copy
 * keeps **the same `handler` object**, so the two surfaces cannot come to behave differently. Two
 * separately built lambdas are identical only until something in the builder becomes conditional.
 *
 * ### Why a copy advertises the client's schema
 *
 * An endpoint carries **names**, not shapes: `inputTypeRef` is a type name and `outputSchema` is a built map
 * with `$ref`s intact. So the same copy means different things in different stores, and resolving it against
 * the client's variant is all it takes for the advertised input and output to be that client's. Nothing is
 * rewritten -- the same property that makes `overlayDefs` work.
 *
 * ### What the wrapper adds
 *
 * The path names the client, so the handler runs bound to it. That is what turns #356's "the variant follows
 * the data's client" from a resolution into a **comparison**: everything downstream reads `cxt.client`, and a
 * target whose `GedraId` disagrees with the path is refused before the shared handler sees it.
 *
 * Theme: #CLCPY.
 */
fun buildClientEndpoints(
    cxt: KdrCxt,
    shared: Collection<KdrEndpoint>,
    clients: Collection<String>,
): List<KdrEndpoint> {
    if (clients.isEmpty()) {
        return emptyList()
    }
    val copyable = shared.filter { hasClientCopy(it) }
    if (copyable.isEmpty()) {
        return emptyList()
    }
    val out = mutableListOf<KdrEndpoint>()
    for (client in clients) {
        for (endpoint in copyable) {
            out.add(copyFor(endpoint, client))
        }
    }
    LogSchema.debug(cxt) {
        "Generated ${out.size} client endpoint(s): ${copyable.size} per client over ${clients.size} client(s)."
    }
    return out
}

/**
 * The section every one of whose endpoints gets a per-client copy.
 *
 * Named rather than inferred: an endpoint is client-shaped when what it reads or writes belongs to a client,
 * which is a fact about the endpoint rather than about its path. `gedra` is the only *section* where that is
 * true of everything in it -- `auth`, `admin` and `operator` are otherwise about the deployment, and copying
 * them wholesale would offer the same answer under several names.
 *
 * Elsewhere an endpoint says so for itself, with [KdrEndpoint.clientShaped] (issue #455). The two are the same
 * property declared at two granularities, which is what this note always implied: `/clientOperator/cfacts`
 * answers with a registry a client's own config may have added to, so it is client-shaped while the rest of its
 * section is not.
 */
private const val CLIENT_SHAPED_SECTION = GEP.gedraSection

/**
 * Whether the shared [endpoint] gets a copy per client, at [clientPath] (issue #455): everything in the `gedra`
 * section, and an endpoint elsewhere that says it is [KdrEndpoint.clientShaped]. The one statement of the rule, for
 * [buildClientEndpoints] and for the endpoint index that reports it (issue #1608).
 *
 * Theme: #CLCPY.
 */
fun hasClientCopy(endpoint: KdrEndpoint): Boolean =
    endpoint.path.startsWith("/${CLIENT_SHAPED_SECTION}/") || endpoint.clientShaped

/**
 * [endpoint] under [client]'s path, bound to that client, with the shared handler untouched.
 *
 * Theme: #CLCPY.
 */
private fun copyFor(endpoint: KdrEndpoint, client: String): KdrEndpoint {
    val shared = endpoint.handler
    return KdrEndpoint(
        path = clientPath(endpoint.path, client),
        method = endpoint.method,
        kind = endpoint.kind,
        namespace = endpoint.namespace,
        description = "${endpoint.description} (as '$client' sees it)",
        inputFields = endpoint.inputFields,
        inputTypeRef = endpoint.inputTypeRef,
        includeLimit = endpoint.includeLimit,
        outputSchema = endpoint.outputSchema,
        forTestingOnly = endpoint.forTestingOnly,
        clientShaped = endpoint.clientShaped,
        // The path is the statement of which client this is for, so the handler is run bound to it and reads
        // `cxt.client` exactly as it does on the shared surface -- which is why the same lambda serves both.
        handler = { c, request ->
            val bound = c.mkSubContext("client:$client", client)
            // The path already said which client this is for, so the request is confined to it: a gedra
            // belonging to another is refused rather than reaching the shared handler. Set here because this
            // is the only place that knows the client came from a path rather than from who is calling.
            bound.clientFromPath = client
            shared(bound, request)
        },
        client = client,
        // The copy is the same endpoint under a client's path, so it carries the same catalog metadata: a
        // client copy of a published endpoint is published, and one of a tagged endpoint keeps the tag (issue
        // #489). Omitting these silently unpublished every client-dynamic endpoint, which is the opposite of
        // what a client-specific surface should be.
        publicApi = endpoint.publicApi,
        tags = endpoint.tags,
        // A per-client copy consumes the same client configuration the base does, so it carries the sync opt-in
        // (issue #618) too -- dropping it left every client-dynamic path syncing nothing, stale to a peer's change.
        needsClientConfig = endpoint.needsClientConfig,
        // And the auth timing floor (issue #1299): a copy that dropped it would answer at the speed the floor hides.
        timingFloor = endpoint.timingFloor,
        // And whether it is polled (issue #1372), which is about who calls it, not which client it is for.
        polled = endpoint.polled,
        // Likewise the list-paging flags (issue #499): the copy shares the output schema, so it must share
        // whether the executor populates `numAvailable` / `hasMore` -- otherwise a client copy of a paged
        // listing declares those fields but never fills them, failing validation (or silently dropping paging).
        hasMore = endpoint.hasMore,
        hasNumAvailable = endpoint.hasNumAvailable,
        // And the summary (issue #791), for the same reason: the shared output schema declares it.
        summaryRef = endpoint.summaryRef,
        // And cursor paging (issue #976): the copy shares the output's `next` and must take `after` as input.
        cursorPaged = endpoint.cursorPaged,
        // And the promise to check every response (issue #1085): it is made of the output schema, which the copy
        // shares -- resolved against the client's variant, where it is as much the contract as on the shared path.
        validateOutput = endpoint.validateOutput,
        // And what an API key may do there (issues #1402, #1403): a copy that dropped `sessionOnly` would let a key
        // reach what only a session may, and one that dropped `keyExchange` would refuse the exchange to read-only keys.
        sessionOnly = endpoint.sessionOnly,
        keyExchange = endpoint.keyExchange,
        // And the principal it acts as (issue #2033), which the boot refuses on a copy: carried so a copy is refused
        // rather than quietly running as its caller.
        actsAs = endpoint.actsAs,
        // And how its answer and its input travel (issue #1403): the copy shares the output schema, which a bare
        // answer's is the result's own type, and a form body is read only where the endpoint says so.
        bareResponse = endpoint.bareResponse,
        formBody = endpoint.formBody,
        // And a raw body (issue #1836): the copy declares the same input, the bytes among it.
        rawBodyMaxBytes = endpoint.rawBodyMaxBytes,
        // And which of its input's failures refuse a request (issue #2139), judged in the client the path names, as the
        // handler is: it is the copy whose types hold the client's own traits to their rules on the way in.
        failuresToRefuse = endpoint.failuresToRefuse?.let { judge ->
            { c, input, failures -> judge(c.mkSubContext("client:$client", client).also { it.clientFromPath = client }, input, failures) }
        },
    )
}
