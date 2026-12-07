package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table

/**
 * The history table, layout 1. The column names and types are a public contract documented in the README; a
 * change needs a new layout number and a migration path.
 *
 * With a [schema] the table is addressed as `schema.table`; it defaults to the schema of [historyName], so a qualified
 * name always addresses its own schema. Exposed quotes the schema and the table part separately. An explicit
 * [schema] is a plain identifier of the case the database folds an unquoted name to, and applies to unqualified names.
 */
internal class SchemaHistoryTable(
    private val historyName: HistoryTableName,
    schema: String? = historyName.schema,
) : Table(if (schema == null) historyName.table else "$schema.${historyName.table}") {
    val installedRank: Column<Int> = integer("installed_rank")
    val version: Column<String> = varchar("version", VERSION_LENGTH)
    val description: Column<String> = varchar("description", DESCRIPTION_LENGTH)
    val kind: Column<String> = varchar("kind", KIND_LENGTH)
    val checksum: Column<String> = varchar("checksum", CHECKSUM_LENGTH)
    val appliedBy: Column<String> = varchar("applied_by", APPLIED_BY_LENGTH)
    val appliedAt: Column<Long> = long("applied_at")
    val executionTimeMillis: Column<Long> = long("execution_time_ms")
    val success: Column<Boolean> = bool("success")

    override val primaryKey: PrimaryKey = PrimaryKey(installedRank)

    /**
     * Reads the installed rank of [row].
     *
     * @throws IllegalStateException if the rank is NULL or not a number; the stored value is not echoed.
     */
    fun rankOf(row: ResultRow): Int {
        val rank =
            try {
                row.getOrNull(installedRank)
            } catch (_: RuntimeException) {
                null
            }
        return rank ?: throw IllegalStateException("History table $historyName: a row has an installed_rank that is NULL or not a number")
    }

    /**
     * Reads [column] of [row], which has the installed rank [rank].
     *
     * @throws IllegalStateException naming the table and the rank if the value is NULL or cannot be converted to
     * the column type; the stored value is not echoed.
     */
    fun <T> valueOf(
        row: ResultRow,
        column: Column<T>,
        rank: Int,
    ): T & Any {
        val value =
            try {
                row.getOrNull(column)
            } catch (_: RuntimeException) {
                throw IllegalStateException("History table $historyName, installed_rank $rank: the ${column.name} is not a valid value")
            }
        return value ?: throw IllegalStateException("History table $historyName, installed_rank $rank: the ${column.name} is NULL")
    }

    /** Reads every column of [row] so that a NULL or unconvertible value fails with the table and rank. */
    fun requireReadable(
        row: ResultRow,
        rank: Int,
    ) {
        for (column in columns) valueOf(row, column, rank)
    }

    companion object {
        const val VERSION_LENGTH = 64
        const val DESCRIPTION_LENGTH = 200

        /** The widest name of a `MigrationKind` the column holds; a longer entry name needs a new layout. */
        const val KIND_LENGTH = 16
        const val CHECKSUM_LENGTH = 67
        const val APPLIED_BY_LENGTH = 100
    }
}
