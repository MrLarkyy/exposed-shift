package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration

/**
 * Thrown when a migration fails while it runs. The migrations before it stay applied, the ones after it are not
 * run, and a history row with `success = false` records the failure. The message tells whether the database
 * rolled the changes back. The [cause] is the original failure.
 *
 * ```
 * try {
 *     shift.migrate()
 * } catch (e: MigrationFailedException) {
 *     println("Migration ${e.migration.version} failed: ${e.cause}")
 * }
 * ```
 *
 * @property migration the migration that failed.
 */
public class MigrationFailedException internal constructor(
    message: String,
    public val migration: Migration,
    cause: Throwable,
) : ShiftException(message, cause)
