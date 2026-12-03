package io.github.mrlarkyy.exposedshift.core.migration

/**
 * The source a migration is written in.
 *
 * The entry names are stable. New entries may be added in a minor release, so a `when` over this type
 * should have an `else` branch.
 */
public enum class MigrationKind {
    /** A migration written as a SQL script. */
    SQL,

    /** A migration written in Kotlin. */
    KOTLIN,
}
