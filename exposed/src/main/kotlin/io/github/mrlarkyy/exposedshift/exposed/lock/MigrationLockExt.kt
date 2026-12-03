package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationLockException
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/**
 * Runs [block] while holding this lock, and releases the lock on every path.
 *
 * A failure of [block] is thrown as it is; a failure of the release is added to it as suppressed. When [block]
 * succeeds, a failure of the release is thrown, because the lock may still be held.
 *
 * @throws MigrationLockException if the lock is not acquired within [timeout], or the thread is interrupted while
 * it waits; the interrupt flag is set again in that case. The message names the timeout, [dialectName] and
 * [historyTable], never the database URL.
 */
internal fun <T> MigrationLock.withLock(
    timeout: Duration,
    dialectName: String,
    historyTable: HistoryTableName,
    block: () -> T,
): T {
    acquireOrThrow(timeout, dialectName, historyTable)
    val result =
        try {
            block()
        } catch (failure: Throwable) {
            try {
                release()
            } catch (releaseFailure: Throwable) {
                failure.addSuppressed(releaseFailure)
            }
            throw failure
        }
    release()
    return result
}

/**
 * Builds the exception for a lock that was lost during a run. The message names [timeout], [dialectName] and
 * [historyTable], never the database URL.
 */
internal fun lockLost(
    dialectName: String,
    historyTable: HistoryTableName,
    timeout: Duration,
): MigrationLockException =
    MigrationLockException(
        "The migration lock on $dialectName was lost during the run (history table ${historyTable.value}); " +
            "the run was stopped before the next change, earlier migrations stay applied",
        timeout.toJavaDuration(),
        null,
    )

private fun MigrationLock.acquireOrThrow(
    timeout: Duration,
    dialectName: String,
    historyTable: HistoryTableName,
) {
    val acquired =
        try {
            acquire(timeout)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw MigrationLockException(
                "Interrupted while waiting for the migration lock on $dialectName " +
                    "(history table ${historyTable.value}, timeout ${timeout.inWholeMilliseconds} ms)",
                timeout.toJavaDuration(),
                interrupted,
            )
        }
    if (!acquired) {
        throw MigrationLockException(
            "Could not acquire the migration lock on $dialectName within ${timeout.inWholeMilliseconds} ms " +
                "(history table ${historyTable.value}); another migration run may still be going, " +
                "or raise lockTimeout",
            timeout.toJavaDuration(),
            null,
        )
    }
}
