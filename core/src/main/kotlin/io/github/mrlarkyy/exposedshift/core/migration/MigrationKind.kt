package io.github.mrlarkyy.exposedshift.core.migration

/**
 * The source a migration is written in.
 *
 * The entry names are stable. New entries may be added in a minor release, so a `when` over this type
 * should have an `else` branch. The names are stored in the `kind` column of the history table, so renaming
 * one would break existing histories. The name `LAYOUT` is reserved for the layout marker row of that table.
 * A name has at most 16 characters, the width of the `kind` column of the history table.
 */
public enum class MigrationKind {
    /** A migration written as a SQL script. */
    SQL,

    /** A migration written in Kotlin. */
    KOTLIN,

    /**
     * The starting point of a database that existed before migrations were managed. The runner writes this row
     * to the history table; a registry never produces a migration of this kind.
     */
    BASELINE,
}
