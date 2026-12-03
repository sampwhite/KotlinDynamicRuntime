package com.dynamicruntime.common.sql

/**
 * The three phases of a standard topic transaction, supplied to [SqlTranUtil.doTran]. [lock] attempts to
 * take the transaction lock and reports whether it succeeded; [insert] creates the lock row (done outside a
 * transaction, after a first lock attempt failed, or first of all for a [freshKey]); [execute] runs the actual
 * work under the lock.
 */
interface SqlTranExecProvider {
    /**
     * True when the caller has just minted the lock row's key, so no row can exist yet and no other writer can name it
     * (a new gedra's id). The row is then inserted first, rather than after a lock that cannot succeed (issue #1997).
     */
    val freshKey: Boolean get() = false

    /** Inserts the row on which the lock will be taken. */
    fun insert()

    /** Attempts to take the lock; returns true if it was acquired. */
    fun lock(): Boolean

    /** Performs the transaction's work under the acquired lock. */
    fun execute()
}
