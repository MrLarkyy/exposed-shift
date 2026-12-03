package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database

/** Creates the [MigrationLock] of one run. */
internal fun interface MigrationLockFactory {
    /** Creates a lock, not yet acquired, for the history table [historyTable] of [database]. */
    fun create(
        database: Database,
        historyTable: HistoryTableName,
    ): MigrationLock
}
