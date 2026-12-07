package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion

/**
 * Why a run was refused with a [MigrationValidationException], in a form a program can branch on. The text of the
 * exception is for people and may change; the type of the reason does not. A later version may add a subtype, so a `when` over it needs an `else`.
 *
 * ```
 * when (val reason = e.reason) {
 *     is MigrationValidationReason.FailedMigration -> alert("repair ${reason.version} first")
 *     is MigrationValidationReason.NewerApplied -> log.warn("database is newer than this application")
 *     else -> throw e
 * }
 * ```
 *
 * A duplicate version or a malformed file name never gets this far: the registry refuses it while it is built, with
 * an [IllegalArgumentException].
 */
public sealed interface MigrationValidationReason {
    /** The version the problem is about. */
    public val version: MigrationVersion

    /** The history holds a row of this migration that is marked as failed: it may be partly applied; see [Shift.repair]. */
    public class FailedMigration internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The registered migration no longer has the checksum it had when it was applied. */
    public class ChecksumMismatch internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The registered migration has another description than the applied one. */
    public class DescriptionChanged internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The migration was applied as one kind (SQL or Kotlin) and is registered as the other. */
    public class KindChanged internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The history holds an applied version above every registered one: the application is older than the database. */
    public class NewerApplied internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** An applied version is not registered, although a newer one is: a migration is missing from the application. */
    public class MissingMigration internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** A registered migration is pending although a newer one was already applied. */
    public class OutOfOrder internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The configured baseline conflicts with the history: it already holds migrations or another baseline. */
    public class BaselineConflict internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason

    /** The history violates its own rules (two baseline rows, a baseline that is not first, a forged checksum). */
    public class CorruptHistory internal constructor(
        override val version: MigrationVersion,
    ) : MigrationValidationReason
}
