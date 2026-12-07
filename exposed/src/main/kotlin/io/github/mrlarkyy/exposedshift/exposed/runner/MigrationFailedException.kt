package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.Migration

/**
 * Thrown when a migration fails while it runs. The migrations before it stay applied, the ones after it are not
 * run, and a history row with `success = false` records the failure. The message tells whether the database
 * rolled the changes back. The [cause] is the original failure.
 *
 * A SQL file the dialect refuses before anything runs (for example a malformed MySQL `DELIMITER` command) also
 * ends in this exception, but the message says the migration was not started and no history row is written.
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
 * For a MySQL or MariaDB script that is refused before it runs because of its `DELIMITER` commands, it is the line of
 * the bad command; if the script uses `DELIMITER`, an unclosed string, quoted name or comment is refused too, at the
 * line of the unclosed opener.
 * MySQL and MariaDB run a script statement by statement, so the line is exact, except for a script that creates a
 * stored program or holds a compound statement without `DELIMITER`, which goes to the database as one text. For such
 * a text the line is taken from what the database reports with its error: the position (PostgreSQL), the statement
 * text (H2) or the text it quotes (MySQL and MariaDB, only when that text occurs once in the file); inside a stored
 * program or a compound statement it can point at a statement of the body instead of the line where the program
 * starts. SQLite and errors reported without any of these leave it `null`.
 */
public class MigrationFailedException internal constructor(
    message: String,
    public val migration: Migration,
    cause: Throwable,
    public val fileName: String? = null,
    public val line: Int? = null,
) : ShiftException(message, cause)
