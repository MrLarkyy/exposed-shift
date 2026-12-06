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
 * For a migration read from a SQL file, [fileName] and [line] say where to look. Neither holds a path.
 *
 * @property migration the migration that failed.
 * @property fileName the name of the SQL file, such as `V2__add_users.sql`, or `null` for a Kotlin migration.
 * @property line the 1-based line of the file where the statement that failed starts, or `null` if it is not known.
 * A script goes to the database as one text, so the line is taken from the position the database reports with its
 * error (PostgreSQL, MySQL and MariaDB syntax errors, H2); SQLite and errors the database reports without a position
 * leave it `null`.
 */
public class MigrationFailedException internal constructor(
    message: String,
    public val migration: Migration,
    cause: Throwable,
    public val fileName: String? = null,
    public val line: Int? = null,
) : ShiftException(message, cause)
