package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException
import java.time.Instant

private const val DEFAULT_MAX_ROWS = 100_000

/**
 * The repository of the history table: creates it, reads its rows and appends rows.
 *
 * [ensureCreated] runs its own transactions; [readAll] and [append] run in the caller's transaction, so a
 * rolled-back transaction leaves no row. Everything read is validated: a bad value fails with an
 * [IllegalStateException] naming the table and the `installed_rank`.
 *
 * An instance owns its table definition and is thread-safe.
 */
internal class SchemaHistory(
    private val tableName: HistoryTableName = HistoryTableName.DEFAULT,
    private val maxRows: Int = DEFAULT_MAX_ROWS,
) {
    private val table = SchemaHistoryTable(tableName)

    /**
     * Creates the table and its layout marker if missing; does nothing if both exist and the layout is supported.
     * A failure caused by a concurrent creation is retried once.
     *
     * @throws IllegalStateException if the table has rows but no marker, or a corrupt or newer marker.
     */
    fun ensureCreated(database: Database) {
        try {
            createOnce(database)
        } catch (_: SQLException) {
            createOnce(database)
        }
    }

    private fun createOnce(database: Database) {
        transaction(database) {
            if (!table.exists()) SchemaUtils.create(table)
        }
        transaction(database) {
            val marker =
                table
                    .selectAll()
                    .where { table.installedRank eq SchemaHistoryLayout.MARKER_RANK }
                    .firstOrNull()
            if (marker != null) {
                SchemaHistoryLayout.checkMarker(tableName, table, marker)
            } else {
                val anyRow =
                    table
                        .selectAll()
                        .limit(1)
                        .toList()
                check(anyRow.isEmpty()) {
                    "History table $tableName has rows but no layout marker; it is not a history table of exposed-shift"
                }
                insertMarker()
            }
        }
    }

    private fun insertMarker() {
        table.insert {
            it[installedRank] = SchemaHistoryLayout.MARKER_RANK
            it[version] = SchemaHistoryLayout.CURRENT.toString()
            it[description] = SchemaHistoryLayout.MARKER_DESCRIPTION
            it[kind] = SchemaHistoryLayout.MARKER_KIND
            it[checksum] = SchemaHistoryLayout.MARKER_CHECKSUM
            it[appliedBy] = SchemaHistoryLayout.MARKER_APPLIED_BY
            it[appliedAt] = 0L
            it[executionTimeMillis] = 0L
            it[success] = true
        }
    }

    /**
     * Reads all entries ordered by rank. Must run inside a transaction.
     *
     * @throws IllegalStateException if the table has more than the maximum number of rows, an invalid row, no
     * valid marker, or two successful rows with an equal version.
     */
    fun readAll(): List<HistoryEntry> {
        val rows =
            table
                .selectAll()
                .orderBy(table.installedRank to SortOrder.ASC)
                .limit(maxRows + 2)
                .toList()
        if (rows.isEmpty()) fail(SchemaHistoryLayout.MARKER_RANK, "the layout marker is missing")
        if (rows.size > maxRows + 1) {
            throw IllegalStateException("History table $tableName has more than $maxRows rows")
        }
        val first = rows[0]
        val firstRank = first[table.installedRank]
        if (firstRank < 0) fail(firstRank, "the rank is negative")
        if (firstRank != SchemaHistoryLayout.MARKER_RANK) fail(SchemaHistoryLayout.MARKER_RANK, "the layout marker is missing")
        SchemaHistoryLayout.checkMarker(tableName, table, first)
        val entries = ArrayList<HistoryEntry>(rows.size - 1)
        val succeeded = HashSet<MigrationVersion>()
        for (index in 1 until rows.size) {
            val entry = toEntry(rows[index])
            if (entry.success && !succeeded.add(entry.migration.version)) {
                fail(entry.installedRank, "the version ${entry.migration.version} is recorded as successful more than once")
            }
            entries.add(entry)
        }
        return java.util.Collections.unmodifiableList(entries)
    }

    /**
     * Appends [entry] in the current transaction. A rank that exists already fails with the database's key
     * violation.
     */
    fun append(entry: HistoryEntry) {
        table.insert {
            it[installedRank] = entry.installedRank
            it[version] = entry.migration.version.toString()
            it[description] = entry.migration.description
            it[kind] = entry.migration.kind.name
            it[checksum] = entry.migration.checksum.toString()
            it[appliedBy] = entry.appliedBy
            it[appliedAt] = entry.appliedAt.toEpochMilli()
            it[executionTimeMillis] = entry.executionTimeMillis
            it[success] = entry.success
        }
    }

    private fun toEntry(row: ResultRow): HistoryEntry {
        val rank = row[table.installedRank]
        if (rank <= 0) fail(rank, "the rank is not positive")
        val rawVersion = row[table.version]
        val rawDescription = row[table.description]
        val rawKind = row[table.kind]
        val rawChecksum = row[table.checksum]
        val rawAppliedBy = row[table.appliedBy]
        limit(rank, "version", rawVersion, SchemaHistoryTable.VERSION_LENGTH)
        limit(rank, "description", rawDescription, SchemaHistoryTable.DESCRIPTION_LENGTH)
        limit(rank, "kind", rawKind, SchemaHistoryTable.KIND_LENGTH)
        limit(rank, "applied_by", rawAppliedBy, SchemaHistoryTable.APPLIED_BY_LENGTH)
        if (rawChecksum.length != SchemaHistoryTable.CHECKSUM_LENGTH) fail(rank, "the checksum has ${rawChecksum.length} characters")
        val kind = MigrationKind.entries.firstOrNull { it.name == rawKind } ?: fail(rank, "the kind is unknown")
        return try {
            HistoryEntry(
                installedRank = rank,
                migration =
                    Migration(
                        MigrationVersion.parse(rawVersion),
                        rawDescription,
                        kind,
                        MigrationChecksum.parse(rawChecksum),
                    ),
                appliedBy = rawAppliedBy,
                appliedAt = Instant.ofEpochMilli(row[table.appliedAt]),
                executionTimeMillis = row[table.executionTimeMillis],
                success = row[table.success],
            )
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("History table $tableName, installed_rank $rank: ${e.message}", e)
        }
    }

    private fun limit(
        rank: Int,
        column: String,
        value: String,
        max: Int,
    ) {
        if (value.length > max) fail(rank, "the $column has ${value.length} characters, at most $max")
    }

    private fun fail(
        rank: Int,
        reason: String,
    ): Nothing = throw IllegalStateException("History table $tableName, installed_rank $rank: $reason")
}
