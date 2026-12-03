package io.github.mrlarkyy.exposedshift.exposed.runner

import java.time.Duration

/**
 * Thrown when the migration lock could not be acquired: the [timeout] ran out because another run holds the lock, or
 * the thread was interrupted while it waited (the [cause] is then the `InterruptedException` and the thread's
 * interrupt flag is set again). Nothing was read or changed in the database. It is also thrown when a held lock is
 * lost during a run (for example a dropped connection); the run checks before the baseline row, before each
 * migration and before `repair` removes rows, so a lock lost while a migration runs is noticed after it finishes. The
 * migrations applied before stay applied. The message names the timeout, the database system and the history
 * table, never the connection URL.
 *
 * ```
 * try {
 *     shift.migrate()
 * } catch (e: MigrationLockException) {
 *     println("Another run holds the lock after ${e.timeout}")
 * }
 * ```
 *
 * @property timeout how long the run was willing to wait for the lock.
 */
public class MigrationLockException internal constructor(
    message: String,
    public val timeout: Duration,
    cause: Throwable?,
) : ShiftException(message, cause)
