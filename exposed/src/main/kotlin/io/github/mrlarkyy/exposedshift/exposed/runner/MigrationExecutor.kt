package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.dialect.ScriptSyntaxException
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration
import io.github.mrlarkyy.exposedshift.exposed.registry.quotedForMessage
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Applies one migration and reports a failure as a [MigrationFailedException].
 *
 * On a database that rolls back schema changes (PostgreSQL, SQLite) the code and the history row run in one
 * transaction, so a failure
 * leaves neither. Elsewhere the changes made before a failure may stay, so a row with `success = false` is
 * committed first, the code runs in a second transaction that turns the row into a success, and a failure leaves
 * the row failed: the next run is refused until the failure is repaired.
 *
 * A migration that opted out of the transaction (`-- shift:no-transaction` or `kotlinWithoutTransaction`) always takes
 * the second route, whatever the database, and its code runs with JDBC autocommit on: every statement commits at once.
 */
internal class MigrationExecutor(
    private val database: Database,
    private val history: SchemaHistory,
) {
    /**
     * Applies [registered] with the history rank [rank].
     *
     * @throws MigrationFailedException if the migration or the writing of its history row fails; when the cause is an
     * `InterruptedException` the thread's interrupt flag is set again.
     */
    fun apply(
        registered: RegisteredMigration,
        rank: Int,
        dialect: MigrationDialect,
        appliedBy: String,
    ) {
        refuseScript(registered, dialect)
        try {
            if (dialect.transactionalDdl && registered.transactional) {
                applyInTransaction(registered, rank, dialect, appliedBy)
            } else {
                applyTracked(registered, rank, dialect, appliedBy, autoCommit = !registered.transactional)
            }
        } catch (failure: MigrationFailedException) {
            if (failure.cause is InterruptedException) Thread.currentThread().interrupt()
            throw failure
        }
    }

    // Nothing is written or run for a script the dialect refuses, so no failed row is left behind.
    private fun refuseScript(
        registered: RegisteredMigration,
        dialect: MigrationDialect,
    ) {
        if (registered !is RegisteredMigration.Sql) return
        try {
            dialect.checkScript(registered.source.sql)
        } catch (refused: IllegalArgumentException) {
            val migration = registered.migration
            throw MigrationFailedException(
                "Migration ${migration.version} ${migration.description.quotedForMessage()} was NOT started on ${dialect.name}: " +
                    refused.message,
                migration,
                refused,
                registered.source.resource.substringAfterLast('/'),
                (refused as? ScriptSyntaxException)?.line,
            )
        }
    }

    private fun applyInTransaction(
        registered: RegisteredMigration,
        rank: Int,
        dialect: MigrationDialect,
        appliedBy: String,
    ) {
        val start = System.nanoTime()
        val appliedAt = Instant.now()
        try {
            // Exposed retries a transaction that fails with an SQLException three times by default; a migration must run once.
            transaction(database) {
                maxAttempts = 1
                runBody(registered, dialect)
                history.append(entry(registered, rank, appliedBy, appliedAt, elapsedMillis(start), success = true))
            }
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            throw failed(registered, dialect, elapsedMillis(start), failure)
        }
    }

    private fun applyTracked(
        registered: RegisteredMigration,
        rank: Int,
        dialect: MigrationDialect,
        appliedBy: String,
        autoCommit: Boolean,
    ) {
        val start = System.nanoTime()
        writePreRow(registered, entry(registered, rank, appliedBy, Instant.now(), 0, success = false), dialect)
        try {
            transaction(database) {
                maxAttempts = 1
                if (autoCommit) {
                    withAutoCommit(dialect) { runBody(registered, dialect) }
                } else {
                    runBody(registered, dialect)
                }
                history.markSucceeded(rank, elapsedMillis(start))
            }
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            val elapsed = elapsedMillis(start)
            recordElapsed(failure, rank, elapsed)
            throw failed(registered, dialect, elapsed, failure)
        }
    }

    private fun writePreRow(
        registered: RegisteredMigration,
        row: HistoryEntry,
        dialect: MigrationDialect,
    ) {
        try {
            transaction(database) {
                maxAttempts = 1
                history.append(row)
            }
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            val migration = registered.migration
            throw MigrationFailedException(
                "Migration ${migration.version} ${migration.description.quotedForMessage()} was NOT started on ${dialect.name}: " +
                    "its history row could not be written, so the migration code did not run",
                migration,
                failure,
                (registered as? RegisteredMigration.Sql)?.source?.resource?.substringAfterLast('/'),
            )
        }
    }

    private fun recordElapsed(
        failure: Throwable,
        rank: Int,
        elapsedMillis: Long,
    ) {
        try {
            transaction(database) {
                maxAttempts = 1
                history.recordElapsed(rank, elapsedMillis)
            }
        } catch (secondary: Exception) {
            failure.addSuppressed(secondary)
        }
    }

    private fun JdbcTransaction.runBody(
        registered: RegisteredMigration,
        dialect: MigrationDialect,
    ) {
        when (registered) {
            is RegisteredMigration.Sql -> dialect.executeScript(this, registered.source.sql)
            is RegisteredMigration.Kotlin -> registered.body(this)
        }
    }

    private fun JdbcTransaction.withAutoCommit(
        dialect: MigrationDialect,
        block: () -> Unit,
    ) {
        val jdbc =
            checkNotNull(connection.connection as? Connection) {
                "The ${dialect.name} connection is not a java.sql.Connection"
            }
        val previous = jdbc.autoCommit
        jdbc.autoCommit = true
        try {
            block()
        } catch (failure: Throwable) {
            try {
                jdbc.autoCommit = previous
            } catch (restore: Exception) {
                failure.addSuppressed(restore)
            }
            throw failure
        }
        jdbc.autoCommit = previous
    }

    private fun entry(
        registered: RegisteredMigration,
        rank: Int,
        appliedBy: String,
        appliedAt: Instant,
        elapsedMillis: Long,
        success: Boolean,
    ) = HistoryEntry(rank, registered.migration, appliedBy, appliedAt, elapsedMillis, success)

    private fun elapsedMillis(start: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private fun failed(
        registered: RegisteredMigration,
        dialect: MigrationDialect,
        elapsedMillis: Long,
        failure: Throwable,
    ): MigrationFailedException {
        val sql = registered as? RegisteredMigration.Sql
        val fileName = sql?.source?.resource?.substringAfterLast('/')
        val line = sql?.let { SqlFailureLine.find(it.source.sql, failure) }
        return MigrationFailedException(describe(registered, dialect, elapsedMillis, line), registered.migration, failure, fileName, line)
    }

    private fun describe(
        registered: RegisteredMigration,
        dialect: MigrationDialect,
        elapsedMillis: Long,
        line: Int?,
    ): String {
        val migration = registered.migration
        val where = if (line != null) ", statement at line $line" else ""
        val source = if (registered is RegisteredMigration.Sql) ", resource ${registered.source.resource.quotedForMessage()}$where" else ""
        val outcome =
            if (!registered.transactional) {
                "it ran outside a transaction (-- shift:no-transaction or kotlinWithoutTransaction), so changes made before " +
                    "the failure may be partly applied, its history row stays marked as failed and the next run is refused " +
                    "until Shift.repair(\"${migration.version}\") is called"
            } else if (dialect.transactionalDdl) {
                "the changes were rolled back"
            } else {
                "this database commits DDL at once; changes made before the failure may be partly applied, " +
                    "its history row stays marked as failed and the next run is refused until Shift.repair(\"${migration.version}\") is called"
            }
        return "Migration ${migration.version} ${migration.description.quotedForMessage()} (${migration.kind}$source) failed on " +
            "${dialect.name} after $elapsedMillis ms; $outcome"
    }
}
