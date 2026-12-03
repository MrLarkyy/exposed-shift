package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.time.Duration

/**
 * The lock of a SQLite database file: an exclusive write transaction on a small database of its own, the file
 * `<database file>-shift.lock` next to the database.
 *
 * The lock lives on a separate connection, because an exclusive transaction on the main database would block the
 * run's own writes. SQLite's file locking works between processes and between connections of one process, and the
 * operating system frees it when a process dies. The lock file is never deleted: removing a file another runner
 * has open would let two runners hold "the" lock at once.
 *
 * A database without a file (in-memory or temporary) cannot be reached from another process, so the lock is
 * a no-op there and creates no file. Two runners on one shared-cache in-memory database are not excluded.
 */
internal class SqliteMigrationLock(
    private val database: Database,
) : MigrationLock {
    private var connection: Connection? = null

    override fun acquire(timeout: Duration): Boolean {
        check(connection == null) { "The SQLite migration lock is already held" }
        val file = mainDatabaseFile() ?: return true
        check('?' !in file) { "The SQLite database file name contains '?', which the migration lock cannot use" }
        val candidate =
            try {
                DriverManager.getConnection("jdbc:sqlite:$file$LOCK_FILE_SUFFIX")
            } catch (failure: SQLException) {
                throw IllegalStateException("The SQLite migration lock file next to the database could not be opened")
            }
        val held =
            try {
                // The driver's own busy wait is native and cannot be interrupted, so the wait happens in pollUntilDeadline.
                candidate.createStatement().use { it.execute("PRAGMA busy_timeout = 0") }
                pollUntilDeadline(timeout) { tryBeginExclusive(candidate) }
            } catch (failure: Throwable) {
                closeSuppressing(candidate, failure)
                throw failure
            }
        if (held) {
            connection = candidate
        } else {
            try {
                candidate.close()
            } catch (failure: SQLException) {
                throw IllegalStateException("The SQLite migration lock connection could not be closed", failure)
            }
        }
        return held
    }

    override fun release() {
        keepingInterruptCleared {
            val held = connection
            connection = null
            if (held != null) giveBack(held)
        }
    }

    private fun giveBack(held: Connection) {
        var failure: SQLException? = null
        try {
            held.createStatement().use { it.execute("ROLLBACK") }
        } catch (rollbackFailure: SQLException) {
            failure = rollbackFailure
        }
        try {
            held.close()
        } catch (closeFailure: SQLException) {
            failure?.addSuppressed(closeFailure) ?: run { failure = closeFailure }
        }
        failure?.let { throw IllegalStateException("The SQLite migration lock could not be released", it) }
    }

    private fun tryBeginExclusive(candidate: Connection): Boolean =
        try {
            candidate.createStatement().use { it.execute("BEGIN EXCLUSIVE") }
            true
        } catch (failure: SQLException) {
            if (failure.errorCode and RESULT_CODE_MASK == SQLITE_BUSY) {
                false
            } else {
                throw IllegalStateException("The SQLite migration lock file next to the database could not be locked", failure)
            }
        }

    private fun mainDatabaseFile(): String? {
        val exposedConnection = database.connector()
        try {
            val jdbc =
                checkNotNull(exposedConnection.connection as? Connection) {
                    "The SQLite connection is not a java.sql.Connection"
                }
            jdbc.createStatement().use { statement ->
                statement.executeQuery("PRAGMA database_list").use { rows ->
                    while (rows.next()) {
                        if (rows.getString("name") == "main") return rows.getString("file")?.takeIf { it.isNotEmpty() }
                    }
                }
            }
            return null
        } finally {
            exposedConnection.close()
        }
    }

    private fun closeSuppressing(
        connection: Connection,
        failure: Throwable,
    ) {
        try {
            connection.close()
        } catch (closeFailure: SQLException) {
            failure.addSuppressed(closeFailure)
        }
    }

    /** The [MigrationLockFactory] that hands out a [SqliteMigrationLock] and does not touch the database yet. */
    object Factory : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = SqliteMigrationLock(database)
    }

    private companion object {
        const val LOCK_FILE_SUFFIX = "-shift.lock"
        const val SQLITE_BUSY = 5
        const val RESULT_CODE_MASK = 0xFF
    }
}
