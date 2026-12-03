package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialect
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.RegisteredMigration
import io.github.mrlarkyy.exposedshift.exposed.registry.quotedForMessage
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Applies one migration: its code and its history row run in one transaction, so on a database that rolls back
 * schema changes a failure leaves neither; elsewhere the changes made before the failure may stay. A failure is
 * recorded as a row with `success = false` in a second transaction, then reported as a [MigrationFailedException].
 */
internal class MigrationExecutor(
    private val database: Database,
    private val history: SchemaHistory,
) {
    /**
     * Applies [registered] with the history rank [rank].
     *
     * @throws MigrationFailedException if the migration or the writing of its history row fails.
     */
    fun apply(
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
                when (registered) {
                    is RegisteredMigration.Sql -> dialect.executeScript(this, registered.source.sql)
                    is RegisteredMigration.Kotlin -> registered.body(this)
                }
                history.append(entry(registered, rank, appliedBy, appliedAt, elapsedMillis(start), success = true))
            }
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            val elapsed = elapsedMillis(start)
            recordFailure(failure, entry(registered, rank, appliedBy, appliedAt, elapsed, success = false))
            throw MigrationFailedException(describe(registered, dialect, elapsed), registered.migration, failure)
        }
    }

    private fun recordFailure(
        failure: Throwable,
        row: HistoryEntry,
    ) {
        try {
            transaction(database) {
                maxAttempts = 1
                history.append(row)
            }
        } catch (secondary: Exception) {
            failure.addSuppressed(secondary)
        }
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

    private fun describe(
        registered: RegisteredMigration,
        dialect: MigrationDialect,
        elapsedMillis: Long,
    ): String {
        val migration = registered.migration
        val source = if (registered is RegisteredMigration.Sql) ", resource ${registered.source.resource.quotedForMessage()}" else ""
        val outcome =
            if (dialect.transactionalDdl) {
                "the changes were rolled back"
            } else {
                "this database commits DDL at once; changes made before the failure may be partly applied"
            }
        return "Migration ${migration.version} ${migration.description.quotedForMessage()} (${migration.kind}$source) failed on " +
            "${dialect.name} after $elapsedMillis ms; $outcome"
    }
}
