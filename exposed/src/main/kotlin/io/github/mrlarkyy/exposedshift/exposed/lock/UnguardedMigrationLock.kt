package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.time.Duration

/**
 * A lock that guards nothing. It stands in for a dialect whose real lock has not been written yet, so that every
 * dialect has a factory and the runner always takes a lock.
 */
internal object UnguardedMigrationLock : MigrationLock {
    override fun acquire(timeout: Duration): Boolean = true

    override fun ensureHeld(): Boolean = true

    override fun release() = Unit

    /** The [MigrationLockFactory] that always hands out [UnguardedMigrationLock]. */
    object Factory : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = UnguardedMigrationLock
    }
}
