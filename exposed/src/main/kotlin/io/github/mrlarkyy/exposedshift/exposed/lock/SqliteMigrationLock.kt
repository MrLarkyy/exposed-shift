package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.time.Duration

private const val LOCK_FILE_SUFFIX = "-shift.lock"
private const val MAX_FILE_NAME_BYTES = 255

/**
 * The lock file of the history table [table] for the SQLite database file [databaseFile]: `<databaseFile>-shift.lock`
 * for the default history table and `<databaseFile>-shift-<table>.lock` for any other. The derivation is fixed:
 * runners of other versions must find the same file to exclude each other.
 *
 * @throws IllegalStateException if the file name, without its directories, is longer than 255 UTF-8 bytes; the
 * message holds the length only, never a path.
 */
internal fun sqliteLockFile(
    databaseFile: String,
    table: String,
): String {
    val suffix = if (table == HistoryTableName.DEFAULT.value) LOCK_FILE_SUFFIX else "-shift-$table.lock"
    val lockFile = databaseFile + suffix
    val name = lockFile.substring(lockFile.lastIndexOfAny(charArrayOf('/', '\\')) + 1)
    val bytes = name.toByteArray(Charsets.UTF_8).size
    check(bytes <= MAX_FILE_NAME_BYTES) {
        "The SQLite migration lock file name is $bytes bytes long; the limit is $MAX_FILE_NAME_BYTES"
    }
    return lockFile
}

/**
 * The lock of a SQLite database file and a history table: an exclusive write transaction on a small database of its
 * own, the file `<database file>-shift.lock` next to the database for the default history table and
 * `<database file>-shift-<history table>.lock` for any other (see [sqliteLockFile]). Locks of different history
 * tables are independent, locks of the same table exclude each other.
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
    private val historyTable: HistoryTableName = HistoryTableName.DEFAULT,
    private val openLockConnection: (String) -> Connection = DriverManager::getConnection,
) : MigrationLock {
    private var connection: Connection? = null
    private var acquired = false

    override fun acquire(timeout: Duration): Boolean {
        check(!acquired) { "The SQLite migration lock is already held" }
        val file =
            mainDatabaseFile() ?: run {
                acquired = true
                return true
            }
        check('?' !in file) { "The SQLite database file name contains '?', which the migration lock cannot use" }
        val candidate =
            try {
                openLockConnection("jdbc:sqlite:${sqliteLockFile(file, historyTable.value)}")
            } catch (failure: SQLException) {
                throw lockFailure("The SQLite migration lock file next to the database could not be opened", failure)
            }
        val held =
            try {
                // The driver's own busy wait is native and cannot be interrupted, so the wait happens in pollUntil.
                candidate.createStatement().use { it.execute("PRAGMA busy_timeout = 0") }
                pollUntil(timeout) { tryBeginExclusive(candidate) }
            } catch (failure: Throwable) {
                val thrown = if (failure is SQLException) lockFailure(LOCK_NOT_TAKEN, failure) else failure
                closeSuppressing(candidate, thrown)
                throw thrown
            }
        if (held) {
            connection = candidate
            acquired = true
        } else {
            try {
                candidate.close()
            } catch (failure: SQLException) {
                throw lockFailure("The SQLite migration lock connection could not be closed", failure)
            }
        }
        return held
    }

    /**
     * A lock without a file (in-memory or temporary database) stays held until [release]. Otherwise the lock is held
     * while its connection is open and still inside the exclusive transaction: a second `BEGIN EXCLUSIVE` on that
     * connection fails with `SQLITE_ERROR` as long as the transaction runs, and succeeds, or finds the lock taken,
     * when the transaction is gone.
     */
    override fun ensureHeld(): Boolean {
        if (!acquired) return false
        val held = connection ?: return true
        return try {
            if (held.isClosed) return false
            try {
                held.createStatement().use { it.execute("BEGIN EXCLUSIVE") }
                held.createStatement().use { it.execute("ROLLBACK") }
                false
            } catch (failure: SQLException) {
                failure.errorCode and RESULT_CODE_MASK == SQLITE_ERROR
            }
        } catch (_: SQLException) {
            false
        }
    }

    override fun release() {
        keepingInterruptCleared {
            val held = connection
            connection = null
            acquired = false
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
        failure?.let { throw lockFailure("The SQLite migration lock could not be released", it) }
    }

    private fun tryBeginExclusive(candidate: Connection): Boolean =
        try {
            candidate.createStatement().use { it.execute("BEGIN EXCLUSIVE") }
            true
        } catch (failure: SQLException) {
            if (failure.errorCode and RESULT_CODE_MASK == SQLITE_BUSY) {
                false
            } else {
                throw lockFailure(LOCK_NOT_TAKEN, failure)
            }
        }

    private fun mainDatabaseFile(): String? {
        val exposedConnection = database.connector()
        val file =
            try {
                val jdbc =
                    checkNotNull(exposedConnection.connection as? Connection) {
                        "The SQLite connection is not a java.sql.Connection"
                    }
                readMainDatabaseFile(jdbc)
            } catch (failure: Throwable) {
                val thrown = if (failure is SQLException) lockFailure(FILE_NOT_READ, failure) else failure
                try {
                    exposedConnection.close()
                } catch (closeFailure: SQLException) {
                    thrown.addSuppressed(lockFailure(CONNECTION_NOT_CLOSED, closeFailure))
                }
                throw thrown
            }
        try {
            exposedConnection.close()
        } catch (failure: SQLException) {
            throw lockFailure(CONNECTION_NOT_CLOSED, failure)
        }
        return file
    }

    private fun readMainDatabaseFile(jdbc: Connection): String? {
        jdbc.createStatement().use { statement ->
            statement.executeQuery("PRAGMA database_list").use { rows ->
                while (rows.next()) {
                    if (rows.getString("name") == "main") return rows.getString("file")?.takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    private fun closeSuppressing(
        connection: Connection,
        failure: Throwable,
    ) {
        try {
            connection.close()
        } catch (closeFailure: SQLException) {
            failure.addSuppressed(lockFailure("The SQLite migration lock connection could not be closed", closeFailure))
        }
    }

    /** The [MigrationLockFactory] that hands out a [SqliteMigrationLock] and does not touch the database yet. */
    object Factory : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = SqliteMigrationLock(database, historyTable)
    }

    private companion object {
        const val LOCK_NOT_TAKEN = "The SQLite migration lock file next to the database could not be locked"
        const val FILE_NOT_READ = "The SQLite database file could not be read for the migration lock"
        const val CONNECTION_NOT_CLOSED = "The SQLite connection used to find the database file could not be closed"
        const val SQLITE_ERROR = 1
        const val SQLITE_BUSY = 5
        const val RESULT_CODE_MASK = 0xFF
    }
}
