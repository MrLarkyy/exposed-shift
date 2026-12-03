package io.github.mrlarkyy.exposedshift.core.history

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.displayTextProblem
import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val MAX_APPLIED_BY_LENGTH = 100
private val LAST_INSTANT: Instant = Instant.parse("9999-12-31T23:59:59.999Z")

/**
 * One row of the history table: a migration that was applied (or failed to apply) and when, by whom and how long.
 *
 * The [appliedBy] text follows the display-text rules of [Migration.description]: not blank, at most 100
 * characters, no control, line separator, invisible format characters or unpaired surrogates. The [appliedAt]
 * instant is truncated to milliseconds, because the history table stores epoch milliseconds, and must lie between
 * [Instant.EPOCH] and the end of the year 9999.
 *
 * Instances are immutable and thread-safe.
 *
 * ```
 * val entry = HistoryEntry(
 *     installedRank = 1,
 *     migration = migration,
 *     appliedBy = "deploy",
 *     appliedAt = Instant.now(),
 *     executionTimeMillis = 42,
 *     success = true,
 * )
 * ```
 *
 * @property installedRank the position in the history, starting at 1; unique.
 * @property migration the migration that was applied.
 * @property appliedBy who applied it.
 * @property appliedAt when it was applied, in whole milliseconds.
 * @property executionTimeMillis how long it ran, not negative.
 * @property success false if the migration failed and the row records the failure.
 * @throws IllegalArgumentException if a value is invalid.
 */
public class HistoryEntry(
    public val installedRank: Int,
    public val migration: Migration,
    public val appliedBy: String,
    appliedAt: Instant,
    public val executionTimeMillis: Long,
    public val success: Boolean,
) {
    public val appliedAt: Instant = appliedAt.truncatedTo(ChronoUnit.MILLIS)

    init {
        if (installedRank < 1) fail("the rank must be at least 1, got $installedRank")
        appliedBy.displayTextProblem("applied-by text", MAX_APPLIED_BY_LENGTH)?.let { fail(it) }
        if (this.appliedAt < Instant.EPOCH || this.appliedAt > LAST_INSTANT) {
            fail("the applied-at instant is outside 1970-01-01 to 9999-12-31")
        }
        if (executionTimeMillis < 0) fail("the execution time is negative: $executionTimeMillis")
    }

    private fun fail(reason: String): Nothing = throw IllegalArgumentException("Invalid history entry at rank $installedRank: $reason")

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistoryEntry) return false
        return installedRank == other.installedRank &&
            migration == other.migration &&
            appliedBy == other.appliedBy &&
            appliedAt == other.appliedAt &&
            executionTimeMillis == other.executionTimeMillis &&
            success == other.success
    }

    override fun hashCode(): Int {
        var result = installedRank
        result = 31 * result + migration.hashCode()
        result = 31 * result + appliedBy.hashCode()
        result = 31 * result + appliedAt.hashCode()
        result = 31 * result + executionTimeMillis.hashCode()
        result = 31 * result + success.hashCode()
        return result
    }

    override fun toString(): String =
        "HistoryEntry(installedRank=$installedRank, migration=$migration, appliedBy=${appliedBy.quotedForMessage()}, " +
            "appliedAt=$appliedAt, executionTimeMillis=$executionTimeMillis, success=$success)"
}
