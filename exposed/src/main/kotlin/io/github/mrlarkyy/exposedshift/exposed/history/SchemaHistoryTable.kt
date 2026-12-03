package io.github.mrlarkyy.exposedshift.exposed.history

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table

/**
 * The history table, layout 1. The column names and types are a public contract documented in the README; a
 * change needs a new layout number and a migration path.
 */
internal class SchemaHistoryTable(
    name: HistoryTableName,
) : Table(name.value) {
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

    companion object {
        const val VERSION_LENGTH = 64
        const val DESCRIPTION_LENGTH = 200
        const val KIND_LENGTH = 16
        const val CHECKSUM_LENGTH = 67
        const val APPLIED_BY_LENGTH = 100
    }
}
