package com.dynamicruntime.common.sql

import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.endpoint.ETAG
import com.dynamicruntime.common.endpoint.SchModule
import com.dynamicruntime.common.endpoint.schemaModule
import com.dynamicruntime.common.operator.OPS
import com.dynamicruntime.common.exception.KdrException
// Referenced from checkReady's documentation: it is the gate that decides which components' tables exist.
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.ServiceInitializer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The operational database service: it maps topics to their runtime [SqlTopic] objects and databases,
 * driving table creation, while the table *definitions* live in the read-only schema store
 * ([com.dynamicruntime.common.context.KdrSchemaStore.tables], populated through the collector/`SchemaService`
 * pipeline, the same way endpoints are). A topic's tables are those in the store whose
 * [KdrTable.topic] matches.
 *
 * Rewritten from the prior-art `SqlTopicService`, with the shard dimension removed. Config-driven database
 * selection (file H2 / Postgres, secrets) arrives in a later pass; for now every database is in-memory H2.
 */
class SqlTopicService : ServiceInitializer {
    override val serviceName: String = SqlTopicService.serviceName

    val topics: MutableMap<String, SqlTopic> = ConcurrentHashMap()
    val databases: MutableMap<String, SqlDatabase> = ConcurrentHashMap()

    var isInMemory: Boolean = true

    /**
     * Consulted (in registration order) after a statement writes rows; see [SqlWriteListener]. Held here
     * rather than on [SqlDatabase] because a database is built lazily from resolved configuration, while this
     * service is the data layer's fixed startup-time entry point -- the same arrangement `RequestService`
     * uses for its content servers.
     */
    val writeListeners = CopyOnWriteArrayList<SqlWriteListener>()

    /** Registers a [SqlWriteListener] (idempotent by identity, so a repeated `checkInit` cannot double it). */
    fun addWriteListener(listener: SqlWriteListener) {
        if (writeListeners.none { it === listener }) {
            writeListeners.add(listener)
        }
    }

    /** Told when a transaction is about to open (issue #1266); see [SqlTranListener]. */
    val tranListeners = CopyOnWriteArrayList<SqlTranListener>()

    /** Registers a [SqlTranListener] (idempotent by identity, as [addWriteListener] is). */
    fun addTranListener(listener: SqlTranListener) {
        if (tranListeners.none { it === listener }) {
            tranListeners.add(listener)
        }
    }

    override fun checkInit(cxt: KdrCxt) {
        isInMemory = (cxt.instanceConfig.get(ACFG.inMemoryOnly) as? Boolean) ?: DbEnv.resolveInMemoryOnly(cxt)
    }

    /**
     * Creates every topic the schema store declares, so all table creation happens **here**, at startup, as
     * the system user -- not lazily inside whichever request happens to touch a topic first.
     *
     * Lazy creation is not safe for a topic whose tables are not all present yet. Creating a table is DDL, and
     * [SqlDatabase.executeSchemaChangeSql] rightly refuses to run DDL on behalf of an end user, so a request
     * from a logged-in user that is the first to touch such a topic fails outright with "Schema-change SQL may
     * only be executed by the system user". That went unnoticed because an *anonymous* caller's userId is
     * [CL.systemUserId] (both are 0), so it satisfies the guard by coincidence -- meaning the failure appears
     * only when a signed-in user makes the first request after a deployment that added a table, on a database
     * that already has the rest of the topic. Which is to say: exactly on upgrade, and never in a fresh
     * in-memory test.
     *
     * Doing it in [checkReady] means a database that cannot be reached, or a table that cannot be created,
     * fails the startup that introduced it rather than the first user unlucky enough to trigger it.
     *
     * **This creates tables for the components that are actually loaded, not for every component that
     * exists.** It reads the schema store, and `InstanceRegistry` only calls
     * [ComponentDefinition.addSchema] -- the method that contributes tables -- for a component whose
     * [ComponentDefinition.isLoaded] is true. So an optional component that is switched off has no tables in
     * the store and gets none created; `isLoaded` is the lever, exactly as its own doc anticipates.
     *
     * The distinction to keep in mind is that a component has **two** gates: schema is contributed when
     * `isLoaded`, while services need `isLoaded && isActive`. A component that is loaded but *inactive*
     * therefore contributes tables while running nothing, and this creates them -- where previously they
     * would have been created only if something touched the topic, which with no services running likely
     * never happened. Nothing overrides either method today (both default to true), so no such component
     * exists yet. But when optional components arrive, "installed but switched off" wants `isLoaded = false`
     * rather than `isActive = false`, or the switched-off component still gets its tables.
     */
    override fun checkReady(cxt: KdrCxt) {
        for (topicName in cxt.getGlobalSchema().tables.values.map { it.topic }.toSet()) {
            getOrCreateTopic(cxt, topicName)
        }
    }

    /**
     * Closes the databases (issue #1921). One of the first services initialized, so one of the last shut down: after
     * the jobs, the requests, and everything else that writes to them.
     */
    override fun onShutdown(cxt: KdrCxt) {
        for (db in databases.values) db.closeForShutdown()
    }

    /**
     * Returns the runtime topic for [topicName], creating it (and its tables) on first use. Returns null if
     * no table in the schema store declares that topic.
     */
    fun getOrCreateTopic(cxt: KdrCxt, topicName: String): SqlTopic? {
        topics[topicName]?.let { return it }
        synchronized(topics) {
            topics[topicName]?.let { return it }
            val tables = cxt.getGlobalSchema().tables.values.filter { it.topic == topicName }
            if (tables.isEmpty()) {
                return null
            }
            val db = getOrCreateDatabase(cxt)
            val sqlTopic = SqlTopic(topicName, db, tables)
            sqlTopic.init(SqlCxt(cxt, sqlTopic))
            topics[topicName] = sqlTopic
            return sqlTopic
        }
    }

    /**
     * Reconciles [topicName] from an **explicit** [tables] list and caches it, for the boot-time stored-config
     * load (issue #614) that must read a topic **before** the schema store exists. The ordinary
     * [getOrCreateTopic] reads its tables from `cxt.getGlobalSchema()`, which is empty until `SchemaService.checkInit`
     * compiles the store -- and the load has to run before that, so the configs are in the collector when the
     * store is built. This takes the topic's whole table set from the collector instead, so the read does not
     * depend on the store; and because it caches into [topics], a later [getOrCreateTopic] returns this same
     * topic without consulting the store, so every ordinary read path (`mkSqlCxt`) works unchanged afterward.
     *
     * It resolves the database selection first ([checkInit], idempotent), because this may run before the
     * startup pass reaches [SqlTopicService]'s own `checkInit`, and [getOrCreateDatabase] reads [isInMemory] --
     * which still holds its default until then, so a real deployment would otherwise pick in-memory H2.
     */
    fun reconcileTopicFromTables(cxt: KdrCxt, topicName: String, tables: List<KdrTable>): SqlTopic {
        topics[topicName]?.let { return it }
        synchronized(topics) {
            topics[topicName]?.let { return it }
            checkInit(cxt) // resolve isInMemory / DB selection if the startup pass has not reached us yet
            val db = getOrCreateDatabase(cxt)
            val sqlTopic = SqlTopic(topicName, db, tables)
            sqlTopic.init(SqlCxt(cxt, sqlTopic))
            topics[topicName] = sqlTopic
            return sqlTopic
        }
    }

    /**
     * Resolves the (single, shared) database for this instance, building it from the resolved configuration
     * on first use. Configuration comes from an explicit `db` config, else the `KDR_DB_*` environment, else
     * [isInMemory] (which, when true, forces in-memory H2 — see [SqlDbBuilder.resolveDbConfig]).
     */
    fun getOrCreateDatabase(cxt: KdrCxt): SqlDatabase {
        val config = SqlDbBuilder.resolveDbConfig(cxt, isInMemory)
        val dbName = SqlDbBuilder.dbNameOf(config)
        return databases.computeIfAbsent(dbName) { SqlDbBuilder.createDatabase(cxt, it, config) }
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "SqlTopicService"

        /** The service; throws naming it on a node that does not run it. */
        fun get(cxt: KdrCxt): SqlTopicService = cxt.instanceConfig.get(serviceName) as? SqlTopicService
            ?: throw KdrException("The $serviceName is not available on this node.")

        /** Builds a [SqlCxt] bound to [topic], resolving (and initializing) the topic through the service. */
        fun mkSqlCxt(cxt: KdrCxt, topic: String): SqlCxt {
            val service = get(cxt)
            val sqlTopic = service.getOrCreateTopic(cxt, topic)
                ?: throw KdrException("Could not create SQL context: no tables registered for topic $topic.")
            return SqlCxt(cxt, sqlTopic)
        }

        /**
         * The topic-service endpoints: a list-tables endpoint that dumps the table catalog from the schema
         * store, mirroring `SchemaService`'s `/schema/endpoints`. Defined with the service that owns it.
         *
         * It sits under the **`operator`** section (issue #273), not the anonymous `db` one it began in. The
         * dump is an accurate map of the data model -- every table, column, its schema, and the unique indexes
         * (so, where credentials live and how logins are keyed) -- which is reconnaissance material, not
         * something to hand any anonymous caller. Unlike `/schema/endpoints`, which filters by what the caller
         * may call, this filters nothing, so the section gate is the whole of its protection.
         */
        fun schema(cxt: KdrCxt): SchModule = schemaModule(cxt, "kdr.sql") {
            // The TableInfo type is owned by KdrTable, alongside its serialization (toJsonMap).
            KdrTable.defineInfoType(this)
            listEndpoint(
                OPS.dbTablesPath,
                "Lists the database tables registered for this instance.",
                outputRef = KdrTable.infoTypeName,
                tags = setOf(ETAG.internal),
            ) { c, _ -> listTables(c) }
        }

        /** Handler for `/operator/db/tables`: dump every registered table's attributes, sorted by name. */
        fun listTables(cxt: KdrCxt): List<Map<String, Any?>> =
            cxt.getGlobalSchema().tables.values
                .sortedBy { it.tableName }
                .map { it.toJsonMap() } // KdrTable owns its own serialization
    }
}
