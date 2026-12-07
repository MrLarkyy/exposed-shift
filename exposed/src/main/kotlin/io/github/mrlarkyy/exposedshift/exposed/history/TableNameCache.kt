package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata

/**
 * Exposed caches the table names of a [Database] until its caches are reset. SQL migrations run as plain JDBC
 * statements, another runner creates tables on its own connection and a failed migration may be rolled back, so none
 * of these changes reach that cache; it is cleared here before the table names are read and after migrations ran.
 *
 * The cache is not synchronised, so runs of several `Shift` instances on one [Database] take turns for every access
 * Shift makes to it, see [guarded].
 */
internal object TableNameCache {
    /**
     * Runs [block] while holding the monitor of [database], the one lock for every access to its table-name cache.
     * The monitor is re-entrant and belongs to the [Database] itself, so nothing is stored here and other databases are
     * not affected. Keep [block] to metadata reads and history-table changes, never a migration.
     */
    inline fun <T> guarded(
        database: Database,
        block: () -> T,
    ): T = synchronized(database) { block() }

    /** Clears the cache of the database of the current transaction. Must run inside a transaction. */
    fun reset() {
        guarded(TransactionManager.current().db) { currentDialectMetadata.resetCaches() }
    }

    /**
     * Clears the cache of [database] in a transaction of its own. Call it outside a transaction.
     *
     * @throws IllegalStateException if the database cannot be reached for it.
     */
    fun reset(database: Database) {
        try {
            transaction(database) { reset() }
        } catch (failure: Exception) {
            throw IllegalStateException(
                "The schema changes were made, but Exposed's cached table names could not be cleared afterwards",
                failure,
            )
        }
    }

    /**
     * Runs [changes], then clears the cache of [database] as [reset] does, also when [changes] fail: a failure to clear
     * it is then added to theirs as suppressed. Call it outside a transaction.
     */
    inline fun <T> resetAfter(
        database: Database,
        changes: () -> T,
    ): T {
        val result =
            try {
                changes()
            } catch (failure: Throwable) {
                if (failure !is VirtualMachineError) {
                    try {
                        reset(database)
                    } catch (secondary: IllegalStateException) {
                        failure.addSuppressed(secondary)
                    }
                }
                throw failure
            }
        reset(database)
        return result
    }
}
