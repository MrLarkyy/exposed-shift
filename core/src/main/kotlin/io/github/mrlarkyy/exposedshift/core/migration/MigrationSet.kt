package io.github.mrlarkyy.exposedshift.core.migration

import java.util.Collections

/**
 * A set of migrations ordered by ascending version, with no two migrations sharing a version.
 *
 * - The order does not depend on the order of the input.
 * - Versions that compare equal are duplicates, even when written differently (`1` and `1.0`), and are rejected
 *   whatever their [MigrationKind].
 * - Gaps are allowed: versions need not be contiguous, date-style versions never are. Whether a pending
 *   version is older than an already applied one is decided by the runner against the history, not here.
 * - An empty set is valid.
 *
 * Instances are immutable and thread-safe.
 *
 * ```
 * val set = MigrationSet.of(listOf(second, first))
 * check(set.migrations == listOf(first, second))
 * ```
 *
 * @property migrations the migrations in ascending version order, as an unmodifiable list.
 */
public class MigrationSet private constructor(
    public val migrations: List<Migration>,
) {
    override fun equals(other: Any?): Boolean = this === other || (other is MigrationSet && migrations == other.migrations)

    override fun hashCode(): Int = migrations.hashCode()

    override fun toString(): String = "MigrationSet(${migrations.joinToString { it.version.toString().quotedForMessage() }})"

    public companion object {
        /**
         * Orders [migrations] by version.
         *
         * @throws IllegalArgumentException if two migrations have equal versions.
         */
        @JvmStatic
        public fun of(migrations: Iterable<Migration>): MigrationSet {
            val sorted = migrations.sortedWith(compareBy { it.version })
            for (index in 1 until sorted.size) {
                val previous = sorted[index - 1]
                val current = sorted[index]
                if (previous.version == current.version) {
                    throw IllegalArgumentException(
                        "Duplicate migration version: ${describe(previous)} and ${describe(current)} have the same version",
                    )
                }
            }
            return MigrationSet(Collections.unmodifiableList(sorted))
        }

        private fun describe(migration: Migration): String =
            "${migration.version.toString().quotedForMessage()} (${migration.description.quotedForMessage()}, ${migration.kind})"
    }
}
