package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import java.sql.Connection
import java.time.Duration

/**
 * The validated settings of a [Shift]. A [lockFactory] of `null` means the lock of the database's dialect; a
 * [sqliteLockConnection] of `null` means the lock file is opened with `DriverManager`.
 */
internal data class ShiftConfig(
    val historyTable: HistoryTableName,
    val appliedBy: String,
    val baseline: Migration?,
    val lockTimeout: Duration,
    val lockFactory: MigrationLockFactory? = null,
    val sqliteLockConnection: ((String) -> Connection)? = null,
)
