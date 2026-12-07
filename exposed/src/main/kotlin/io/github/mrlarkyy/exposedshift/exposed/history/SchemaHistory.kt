package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.SQLException
import java.time.DateTimeException
import java.time.Instant
import java.util.Collections

private const val DEFAULT_MAX_ROWS = 100_000
private const val MAX_ROWS_LIMIT = Int.MAX_VALUE - 2

/**
 * The repository of the history table: creates it, reads its rows, appends rows and finishes or removes failed ones.
 *
 * [ensureCreated] runs its own transactions; the other operations run in the caller's transaction, so a
 * rolled-back transaction leaves no change. Everything read is validated: a bad value fails with an
 * [IllegalStateException] naming the table and the `installed_rank`.
 *
 * An instance owns its table definition and is thread-safe.
 */
internal class SchemaHistory(
    private val tableName: HistoryTableName = HistoryTableName.DEFAULT,
    private val maxRows: Int = DEFAULT_MAX_ROWS,
) {
    private val table = SchemaHistoryTable(tableName)

    init {
        require(maxRows in 1..MAX_ROWS_LIMIT) { "maxRows must be 1 to $MAX_ROWS_LIMIT, was $maxRows" }
    }

    /**
     * Creates the table and its layout marker if missing; does nothing if both exist and the layout is supported.
     * A failure caused by a concurrent creation is retried once in each of the two steps,
     * creating the table and checking or inserting the marker.
     *
     * Call it outside a transaction: it runs its own, and inside an open transaction of [database] it would reuse
     * that one, so the retry would not see a fresh transaction.
     *
     * Only a new table gets the [dialect]'s table options; an existing table is never altered. With `dialect = null`
     * the dialect is looked up from [database] inside the retried step.
     *
     * The schema of a qualified table is never created. If creating a qualified table still fails after the retry,
     * the failure is rethrown without the driver message (it may carry the JDBC URL) and with the table, the
     * schema and the dialect named.
     *
     * @throws IllegalStateException if the table has rows but no marker, or a corrupt or newer marker, if
     * `dialect` is `null` and [database] is not a supported database, or if a qualified table cannot be created.
     */
    fun ensureCreated(
        database: Database,
        dialect: MigrationDialect? = null,
    ) {
        val schema = tableName.schema
        if (schema == null) {
            retryOnce { createTable(database, (dialect ?: MigrationDialects.of(database)).historyTableOptions) }
        } else {
            val resolved = dialect ?: MigrationDialects.of(database)
            try {
                retryOnce { createTable(database, resolved.historyTableOptions) }
            } catch (e: SQLException) {
                throw IllegalStateException(
                    "The history table $tableName could not be created on ${resolved.name}; " +
                        "check that the schema $schema exists and the user may create tables in it",
                    e,
                )
            }
        }
        retryOnce { checkOrInsertMarker(database) }
    }

    /**
     * Whether the history table exists. Must run inside a transaction.
     *
     * Exposed caches the table names of a [Database] until its caches are reset, so another runner or process may have
     * created the table since; the cache is cleared first and the answer reflects the database now.
     */
    fun exists(): Boolean =
        TableNameCache.guarded(TransactionManager.current().db) {
            TableNameCache.reset()
            table.exists()
        }

    private inline fun retryOnce(step: () -> Unit) {
        try {
            step()
        } catch (_: SQLException) {
            step()
        }
    }

    private fun createTable(
        database: Database,
        options: String?,
    ) {
        transaction(database) {
            TableNameCache.guarded(database) {
                if (!exists()) {
                    if (options == null) {
                        SchemaUtils.create(table)
                    } else {
                        withTableOptions(table.ddl, options).forEach { exec(it) }
                        TableNameCache.reset()
                    }
                }
            }
        }
    }

    private fun checkOrInsertMarker(database: Database) {
        transaction(database) {
            val first =
                table
                    .selectAll()
                    .orderBy(table.installedRank to SortOrder.ASC)
                    .limit(1)
                    .firstOrNull()
            when {
                first == null -> insertMarker()
                table.rankOf(first) == SchemaHistoryLayout.MARKER_RANK -> SchemaHistoryLayout.checkMarker(tableName, table, first)
                else -> error("History table $tableName has rows but no layout marker; it is not a history table of exposed-shift")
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
    fun readAll(): List<HistoryEntry> = validate(queryRows())

    /**
     * Reads all entries like [readAll], but only when the table is ready as it is: it exists, has rows and its first
     * row has the rank of the layout marker. Returns `null` otherwise, which are the cases [ensureCreated] would
     * write to or reject. Must run as the first statement of its own transaction; a missing table fails with an
     * [SQLException]. It touches no metadata or table-name cache of Exposed.
     *
     * A qualified history table always reads its own schema and ignores [schema]. For an unqualified one, with a
     * [schema] the table of that schema is read; without one, the table the connection's search path resolves.
     * The caller passes a plain identifier in the case the database folds an unquoted name to. Where Exposed folds a
     * keyword table part differently with a schema than without one (H2), the unqualified table is read, because
     * the connection's current schema resolves it.
     *
     * @throws IllegalStateException as [readAll], for rows that are present but invalid.
     */
    fun readIfReady(schema: String? = null): List<HistoryEntry>? {
        val source =
            if (schema == null || tableName.schema != null || foldsDifferentlyWithSchema()) table else SchemaHistoryTable(tableName, schema)
        val rows = queryRows(source)
        if (rows.isEmpty() || source.rankOf(rows[0]) != SchemaHistoryLayout.MARKER_RANK) return null
        return validate(rows, source)
    }

    private fun foldsDifferentlyWithSchema(): Boolean {
        val manager = TransactionManager.current().db.identifierManager
        return manager.inProperCase(tableName.table) != manager.inProperCase("x.${tableName.table}").substringAfter('.')
    }

    private fun queryRows(source: SchemaHistoryTable = table): List<ResultRow> =
        source
            .selectAll()
            .orderBy(source.installedRank to SortOrder.ASC)
            .limit(maxRows + 2)
            .toList()

    private fun validate(
        rows: List<ResultRow>,
        table: SchemaHistoryTable = this.table,
    ): List<HistoryEntry> {
        if (rows.isEmpty()) fail(SchemaHistoryLayout.MARKER_RANK, "the layout marker is missing")
        if (rows.size > maxRows + 1) {
            throw IllegalStateException("History table $tableName has more than $maxRows rows")
        }
        val first = rows[0]
        val firstRank = table.rankOf(first)
        if (firstRank < 0) fail(firstRank, "the rank is negative")
        if (firstRank != SchemaHistoryLayout.MARKER_RANK) fail(SchemaHistoryLayout.MARKER_RANK, "the layout marker is missing")
        SchemaHistoryLayout.checkMarker(tableName, table, first)
        val entries = ArrayList<HistoryEntry>(rows.size - 1)
        val succeeded = HashSet<MigrationVersion>()
        for (index in 1 until rows.size) {
            val entry = toEntry(rows[index], table)
            if (entry.success && !succeeded.add(entry.migration.version)) {
                fail(entry.installedRank, "the version ${entry.migration.version} is recorded as successful more than once")
            }
            entries.add(entry)
        }
        return Collections.unmodifiableList(entries)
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

    /**
     * Marks the failed row with [rank] as successful and stores [elapsedMillis], in the current transaction.
     *
     * @throws IllegalStateException unless exactly one failed row has this rank.
     */
    fun markSucceeded(
        rank: Int,
        elapsedMillis: Long,
    ) {
        val updated =
            table.update({ (table.installedRank eq rank) and (table.success eq false) }) {
                it[success] = true
                it[executionTimeMillis] = elapsedMillis
            }
        check(updated == 1) { "History table $tableName has no single failed row at rank $rank to mark as successful" }
    }

    /**
     * Stores [elapsedMillis] in the failed row with [rank] and leaves it failed, in the current transaction.
     *
     * @throws IllegalStateException unless exactly one failed row has this rank.
     */
    fun recordElapsed(
        rank: Int,
        elapsedMillis: Long,
    ) {
        val updated =
            table.update({ (table.installedRank eq rank) and (table.success eq false) }) {
                it[executionTimeMillis] = elapsedMillis
            }
        check(updated == 1) { "History table $tableName has no single failed row at rank $rank to update" }
    }

    /**
     * Deletes the failed rows with the given [ranks] in the current transaction, never a successful row and never
     * the layout marker.
     *
     * @return how many rows were deleted.
     */
    fun deleteFailed(ranks: Collection<Int>): Int {
        if (ranks.isEmpty()) return 0
        return table.deleteWhere {
            (installedRank inList ranks) and (success eq false) and (installedRank greater SchemaHistoryLayout.MARKER_RANK)
        }
    }

    private fun toEntry(
        row: ResultRow,
        table: SchemaHistoryTable,
    ): HistoryEntry {
        val rank = table.rankOf(row)
        if (rank <= 0) fail(rank, "the rank is not positive")
        table.requireReadable(row, rank)
        val rawVersion = table.valueOf(row, table.version, rank)
        val rawDescription = table.valueOf(row, table.description, rank)
        val rawKind = table.valueOf(row, table.kind, rank)
        val rawChecksum = table.valueOf(row, table.checksum, rank)
        val rawAppliedBy = table.valueOf(row, table.appliedBy, rank)
        limit(rank, "version", rawVersion, SchemaHistoryTable.VERSION_LENGTH)
        limit(rank, "description", rawDescription, SchemaHistoryTable.DESCRIPTION_LENGTH)
        limit(rank, "kind", rawKind, SchemaHistoryTable.KIND_LENGTH)
        limit(rank, "applied_by", rawAppliedBy, SchemaHistoryTable.APPLIED_BY_LENGTH)
        if (rawChecksum.length != SchemaHistoryTable.CHECKSUM_LENGTH) fail(rank, "the checksum has ${rawChecksum.length} characters")
        val kind = MigrationKind.entries.firstOrNull { it.name == rawKind } ?: fail(rank, "the kind is unknown")
        val version =
            try {
                MigrationVersion.parse(rawVersion)
            } catch (_: IllegalArgumentException) {
                fail(rank, "the version is invalid")
            }
        val checksum =
            try {
                MigrationChecksum.parse(rawChecksum)
            } catch (_: IllegalArgumentException) {
                fail(rank, "the checksum is invalid")
            }
        return try {
            HistoryEntry(
                installedRank = rank,
                migration = Migration(version, rawDescription, kind, checksum),
                appliedBy = rawAppliedBy,
                appliedAt = Instant.ofEpochMilli(table.valueOf(row, table.appliedAt, rank)),
                executionTimeMillis = table.valueOf(row, table.executionTimeMillis, rank),
                success = table.valueOf(row, table.success, rank),
            )
        } catch (_: IllegalArgumentException) {
            fail(rank, "the row is invalid")
        } catch (_: DateTimeException) {
            fail(rank, "the row is invalid")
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
