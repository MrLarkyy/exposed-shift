package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion

/**
 * Thrown when the history table and the registered migrations do not agree, before any migration runs: a
 * checksum, description or kind that changed after a migration was applied, an applied version the application
 * does not know (a downgrade, or a missing migration), a pending migration older than an applied one, or a
 * baseline that conflicts with the history. Nothing is applied when this is thrown.
 *
 * Text from the history table or from migration files is quoted and cut in the message, never copied as is.
 *
 * ```
 * try {
 *     shift.migrate()
 * } catch (e: MigrationValidationException) {
 *     println("Problem with version ${e.version}: ${e.message}")
 * }
 * ```
 *
 * @property reason the machine-readable cause, one of the subtypes of [MigrationValidationReason].
 * @property version the version the problem is about, the same as `reason.version`.
 */
public class MigrationValidationException internal constructor(
    message: String,
    public val reason: MigrationValidationReason,
) : ShiftException(message) {
    public val version: MigrationVersion get() = reason.version
}
