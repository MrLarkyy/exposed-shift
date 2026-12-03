package io.github.mrlarkyy.exposedshift.exposed.runner

/**
 * The base of the exceptions the migration runner throws for a problem with the migrations or the history:
 * [MigrationValidationException] when the history and the registered migrations do not agree, and
 * [MigrationFailedException] when a migration fails while it runs, and [MigrationLockException] when the migration
 * lock cannot be acquired.
 *
 * The exceptions have no public constructors. A `catch` can handle all of them in one clause.
 *
 * ```
 * try {
 *     shift.migrate()
 * } catch (e: ShiftException) {
 *     logger.error("Migration stopped: ${e.message}")
 * }
 * ```
 */
public abstract class ShiftException internal constructor(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
