package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import kotlin.time.Duration

/**
 * The validated settings of a [Shift]. A [lockFactory] of `null` means the lock of the database's dialect.
 */
internal data class ShiftConfig(
    val historyTable: HistoryTableName,
    val appliedBy: String,
    val baseline: Migration?,
    val lockTimeout: Duration,
    val lockFactory: MigrationLockFactory? = null,
)
