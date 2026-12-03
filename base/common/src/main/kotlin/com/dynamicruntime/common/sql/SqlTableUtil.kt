package com.dynamicruntime.common.sql

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.exception.SRC
import com.dynamicruntime.common.util.mkUniqueShorterStr
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException

/**
 * Creates and updates database tables from a [KdrTable] definition, adding any missing columns and indexes.
 * Rewritten from the prior-art `SqlTableUtil`, driven by [KdrTable]/[KdrColumn] with the shard dimension
 * dropped. All calls must run inside a [SqlDatabase.withSession] block.
 */
object SqlTableUtil {
    /**
     * Ensures [tableDef] exists (creating or updating it). Returns false if this process has already
     * created/verified the table (so callers can make row provisioning idempotent), true if it acted now.
     */
    fun checkCreateTable(sqlCxt: SqlCxt, tableDef: KdrTable): Boolean {
        if (sqlCxt.sqlDb.hasCreatedTable(tableDef.tableName)) {
            return false
        }
        // One creator at a time in this process (issue #2013). Specs running at once share an in-memory database, each
        // through a service of its own, and H2 does not survive two sessions changing its catalog at once: reading it can
        // throw a ConcurrentModificationException, and two index creations can deadlock. Tables are made only at boot and
        // on a topic's first use, so nothing waits on this once a node is running. Creators in other processes are met by
        // createTable's second look at the catalog instead.
        synchronized(schemaChangeLock) {
            createTable(sqlCxt, tableDef)
        }
        return true
    }

    private val schemaChangeLock = Any()

    /**
     * Creates the table or adds any missing columns/indexes if it already exists.
     *
     * Another creator may make the table, a column, or an index between this reading the catalog and changing it: a spec
     * sharing an in-memory database with this one, or a node booting beside this one against the same database. Nothing
     * holds the catalog between the two. So a change that fails is checked against the catalog again, and one another
     * creator has made is taken as done ([changeUnlessDone], issue #2013); whoever made it, the table ends up as defined.
     */
    fun createTable(sqlCxt: SqlCxt, tableDef: KdrTable) {
        val cxt = sqlCxt.cxt
        val sqlDb = sqlCxt.sqlDb
        val dbTableName = sqlDb.mkSqlTableName(tableDef.tableName)

        // Register column aliases so subsequent field <-> column translation works.
        sqlDb.addDefaultAliases(sqlCxt.topic, tableDef.columns)

        val conn = sqlDb.getMustExist(cxt).getConnection()
            ?: throw KdrException("No connection available on database ${sqlDb.dbName}.")
        try {
            val existing = readColumns(sqlDb, conn, dbTableName)

            val aliases = sqlDb.getAliases(sqlCxt.topic)
            // Applied to every table, including one being created from scratch (issue #303). A fresh table has
            // nothing to drift from, so the check finds nothing -- but it *registers*, and that is the point:
            // otherwise a node whose database happened to be new and a node where this was never wired up
            // report identically, and the second is the one worth noticing.
            SqlSchemaDrift.check(sqlCxt, tableDef, dbTableName, existing, aliases)
            // The columns to add any missing to: those read, or, when another creator made the table first, those it made.
            var columns = existing
            if (existing.isEmpty()) {
                // Create the table from scratch.
                val sb = StringBuilder()
                sb.append("CREATE TABLE ").append(dbTableName).append(" (\n")
                var isFirst = true
                for (col in tableDef.columns) {
                    if (!isFirst) sb.append(",\n")
                    sb.append(' ')
                    appendColumnDeclaration(sb, sqlCxt, aliases, col)
                    isFirst = false
                }
                sb.append(",\n")
                val primaryKeyClause = SqlStmtUtil.createColumnList(sqlCxt, tableDef.primaryKey)
                sb.append(" PRIMARY KEY (").append(primaryKeyClause).append(")\n);")
                val made = changeUnlessDone(cxt, sqlDb, sb.toString()) { readColumns(sqlDb, conn, dbTableName).isNotEmpty() }
                if (!made) columns = readColumns(sqlDb, conn, dbTableName)
            }
            if (columns.isNotEmpty()) {
                // The drift check above ran *before* the ALTERs below, and that ordering is load-bearing
                // (issue #216): a column added by this very boot is necessarily nullable, since the table has
                // rows, and would otherwise be reported as an overdue backfill on the boot that legitimately
                // created it.
                // Add any missing columns. Different databases handle multi-column adds differently, so we do
                // one ALTER per column for simplicity; columns are added rarely enough that this is fine.
                for (col in tableDef.columns) {
                    val colName = aliases.getColumnName(col.name)
                    if (!columns.containsKey(colName)) {
                        val dbType = SqlTypeUtil.toDbType(sqlCxt, col)
                        changeUnlessDone(cxt, sqlDb, "ALTER TABLE $dbTableName ADD COLUMN $colName $dbType") {
                            readColumns(sqlDb, conn, dbTableName).containsKey(colName)
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            throw SqlStmtUtil.mkException("Exception during creation or update of table $dbTableName.", e)
        }

        addIndexes(sqlCxt, dbTableName, tableDef.indexes)
        sqlDb.registerHasCreatedSqlTable(dbTableName)
    }

    /** The table's columns as the database's catalog has them, by name; empty when there is no such table. */
    private fun readColumns(sqlDb: SqlDatabase, conn: Connection, dbTableName: String): Map<String, DbColumnInfo> {
        val existing = HashMap<String, DbColumnInfo>()
        conn.metaData.getColumns(null, null, dbTableName, null).use { rs ->
            while (rs.next()) {
                var name = rs.getString("COLUMN_NAME")
                if (!sqlDb.options.identifiersCaseSensitive && !sqlDb.options.storesLowerCaseIdentifiersInSchema) {
                    // We store identifiers in lower case when identifiers are not case-sensitive.
                    name = name.lowercase()
                }
                // Nullability and the default are read here rather than in a second metadata pass: the
                // drift check (issue #216) asks about the same rows this loop is already walking, and a
                // driver that answers `columnNullableUnknown` is read as nullable so an ambiguous answer
                // produces silence rather than a false alarm.
                val nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls
                existing[name] = DbColumnInfo(name, nullable, rs.getString("COLUMN_DEF") != null)
            }
        }
        return existing
    }

    /**
     * Runs the schema change [sql], answering true; or, when it fails and [isDone] then finds what it would have made
     * already there, answers false: another creator made it between this one's reading the catalog and changing it (see
     * [createTable]). A failure that leaves the change undone is thrown as it was, and so is one whose second look fails
     * too, with that failure suppressed on it: the change's failure is the one that says what went wrong.
     */
    private fun changeUnlessDone(cxt: KdrCxt, sqlDb: SqlDatabase, sql: String, isDone: () -> Boolean): Boolean {
        try {
            sqlDb.executeSchemaChangeSql(cxt, sql)
            return true
        } catch (e: KdrException) {
            if (e.source != SRC.database) throw e
            val done = try {
                isDone()
            } catch (lookFailure: Exception) {
                e.addSuppressed(lookFailure)
                throw e
            }
            if (!done) throw e
            LogSql.debug(cxt) { "Another creator made this first: $sql" }
            return false
        }
    }

    /** Adds any of [indexes] not already present on the database table. */
    fun addIndexes(sqlCxt: SqlCxt, dbTableName: String, indexes: List<KdrIndex>) {
        val sqlDb = sqlCxt.sqlDb
        val cxt = sqlCxt.cxt
        val aliases = sqlDb.getAliases(sqlCxt.topic)
        val conn = sqlDb.getMustExist(cxt).getConnection()
            ?: throw KdrException("No connection available on database ${sqlDb.dbName}.")
        try {
            val existingIndexes = readIndexKeys(conn, dbTableName, aliases)
            for (index in indexes) {
                val colNames = index.fieldNames.map { aliases.getColumnName(it) }
                val key = colNames.joinToString(":")
                if (!existingIndexes.contains(key)) {
                    val indexName = index.name ?: colNames.joinToString("_")
                    // Turn the index name into a global name, capped at 60 chars to stay under identifier limits.
                    val tbIndexName = "idx_${dbTableName}_$indexName"
                    val shortenedName = tbIndexName.mkUniqueShorterStr(60)
                    val uniqueStr = if (index.unique) " UNIQUE" else ""
                    val columnList = SqlStmtUtil.createColumnList(sqlCxt, index.fieldNames)
                    changeUnlessDone(cxt, sqlDb, "CREATE$uniqueStr INDEX $shortenedName ON $dbTableName($columnList)") {
                        readIndexKeys(conn, dbTableName, aliases).contains(key)
                    }
                }
            }
        } catch (e: SQLException) {
            throw SqlStmtUtil.mkException("Exception adding indexes for table $dbTableName.", e)
        }
    }

    /** The table's indexes as the catalog has them, each as its column names joined by `:`. */
    private fun readIndexKeys(conn: Connection, dbTableName: String, aliases: SqlColumnAliases): Set<String> {
        val existingIndexes = HashSet<String>()
        conn.metaData.getIndexInfo(null, null, dbTableName, false, false).use { rs ->
            var curIndexName: String? = null
            val sb = StringBuilder()
            while (rs.next()) {
                val indexName = rs.getString("INDEX_NAME")
                var isAddingTo = true
                if (curIndexName == null || indexName != curIndexName) {
                    if (sb.isNotEmpty()) {
                        existingIndexes.add(sb.toString())
                        sb.setLength(0)
                    }
                    curIndexName = indexName
                    isAddingTo = false
                }
                var column = rs.getString("COLUMN_NAME")
                if (aliases.toLowerCaseColumns) {
                    column = column.lowercase()
                }
                if (isAddingTo) sb.append(":")
                sb.append(column)
            }
            if (sb.isNotEmpty()) {
                existingIndexes.add(sb.toString())
            }
        }
        return existingIndexes
    }

    fun appendColumnDeclaration(sb: StringBuilder, sqlCxt: SqlCxt, aliases: SqlColumnAliases, col: KdrColumn) {
        val colName = aliases.getColumnName(col.name)
        val dbType = SqlTypeUtil.toDbType(sqlCxt, col)
        val extra = if (col.required) " not null" else ""
        sb.append(colName).append(" ").append(dbType).append(extra)
    }
}
