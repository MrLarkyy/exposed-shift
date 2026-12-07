package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration

/**
 * The lock of an H2 database: a row lock on the one row of the table `<history table>_lock`. For a schema-qualified
 * history table the lock table is in that schema, so it must exist; otherwise it is in the current schema.
 *
 * H2 has no advisory locks, and the history table does not exist yet when the lock is taken, so the lock has a small
 * table of its own. It is created on first use and kept; the row is locked with `SELECT ... FOR UPDATE NOWAIT` in a
 * transaction on a session that belongs to the lock, and `ROLLBACK` or the end of the session frees it, so a crashed
 * runner frees it too. `NOWAIT` makes H2 fail at once, so the wait is ours and an interrupt reaches it; H2 itself
 * swallows an interrupt while it waits for a row lock. `NOWAIT` takes effect from H2 2.2.220; older versions parse and
 * ignore it, so the lock needs H2 2.2.220 or newer. A named in-memory database behaves like a file database, because the lock lives in the
 * database; an unnamed `jdbc:h2:mem:` database is private to one connection and cannot be shared.
 *
 * The lock holds one connection from `Database.connector()` for the whole run next to the connection the run
 * uses, so a connection pool needs one lock connection per running run plus one for the run's transactions.
 */
internal class H2MigrationLock(
    private val database: Database,
    private val historyTable: HistoryTableName,
) : MigrationLock {
    private var held: Session? = null

    override fun acquire(timeout: Duration): Boolean {
        check(held == null) { "The H2 migration lock is already held" }
        var session: Session? = null
        var closeConnection: () -> Unit = {}
        try {
            val lockTable = lockTableName()
            val exposedConnection = database.connector()
            closeConnection = exposedConnection::close
            val jdbc =
                checkNotNull(exposedConnection.connection as? Connection) {
                    "The H2 connection is not a java.sql.Connection"
                }
            session = Session(jdbc, jdbc.autoCommit, exposedConnection::close)
            jdbc.autoCommit = true
            prepareTable(jdbc, lockTable)
            jdbc.autoCommit = false
            val acquired = pollUntil(timeout) { tryLockRow(jdbc, lockTable) }
            if (acquired) {
                held = session
                return true
            }
        } catch (failure: Throwable) {
            val thrown = if (failure is SQLException) lockFailure("The H2 migration lock could not be taken", failure) else failure
            val cleanupFailure = close(session, closeConnection)
            if (cleanupFailure != null) thrown.addSuppressed(lockFailure(SESSION_NOT_CLOSED, cleanupFailure))
            throw thrown
        }
        val cleanupFailure = close(session, closeConnection)
        if (cleanupFailure != null) throw lockFailure(SESSION_NOT_CLOSED, cleanupFailure)
        return false
    }

    /**
     * The row lock belongs to the open transaction of the lock's own session, and only the lock uses that session, so
     * the lock is held while the session is open, valid and still in the transaction; a closed or dropped session
     * has lost it.
     */
    override fun ensureHeld(): Boolean {
        val jdbc = held?.jdbc ?: return false
        return try {
            !jdbc.isClosed && !jdbc.autoCommit && jdbc.isValid(VALID_CHECK_SECONDS)
        } catch (_: SQLException) {
            false
        }
    }

    override fun release() {
        keepingInterruptCleared {
            val session = held
            held = null
            if (session != null) {
                val failure = close(session, session.closeConnection)
                if (failure != null) throw lockFailure("The H2 migration lock could not be released", failure)
            }
        }
    }

    /** Frees the row lock, restores the auto-commit mode of the session and closes it; returns the first failure. */
    private fun close(
        session: Session?,
        closeConnection: () -> Unit,
    ): Throwable? {
        var failure: Throwable? = null

        fun step(action: () -> Unit) {
            try {
                action()
            } catch (stepFailure: SQLException) {
                failure?.addSuppressed(stepFailure) ?: run { failure = stepFailure }
            }
        }
        if (session != null) {
            step { session.jdbc.rollback() }
            step { session.jdbc.autoCommit = session.originalAutoCommit }
        }
        try {
            closeConnection()
        } catch (closeFailure: SQLException) {
            failure?.addSuppressed(closeFailure) ?: run { failure = closeFailure }
        }
        return failure
    }

    /**
     * The quoted lock table. An unqualified history table keeps the table in the current schema; a qualified one puts it
     * in the schema of the history table, quoted the way Exposed quotes a schema name, so a schema called like a keyword
     * works. Runs inside the failure handling of [acquire], because the quoting needs a transaction.
     *
     * @throws IllegalStateException if the table part is a keyword that Exposed folds differently with a schema than
     * without one, which would make `schema.table` and `table` two different history tables sharing one lock.
     */
    private fun lockTableName(): String {
        val quotedTable = "\"${historyTable.table}$LOCK_TABLE_SUFFIX\""
        val schema = historyTable.schema ?: return quotedTable
        // Exposed folds the case of the whole qualified name and then quotes each part (Transaction.identity), and the
        // keyword list it needs belongs to the current dialect, which needs a transaction.
        val quotedSchema =
            transaction(database) {
                maxAttempts = 1
                val manager = database.identifierManager
                val folded = manager.inProperCase("$schema.${historyTable.table}")
                check(manager.inProperCase(historyTable.table) == folded.substringAfter('.')) {
                    "History table ${historyTable.value}: the table part is a keyword that H2 folds differently with a schema " +
                        "than without one, so the name would address another table than ${historyTable.table}; " +
                        "use a table name that is not a keyword or leave the schema out"
                }
                manager.quoteIfNecessary(folded.substringBefore('.'))
            }
        return "$quotedSchema.$quotedTable"
    }

    private fun prepareTable(
        jdbc: Connection,
        lockTable: String,
    ) {
        try {
            createAndSeed(jdbc, lockTable)
        } catch (first: SQLException) {
            // Two runners creating the table at once: one of them can fail, the table exists afterwards.
            try {
                createAndSeed(jdbc, lockTable)
            } catch (second: SQLException) {
                val subject =
                    historyTable.schema?.let {
                        "The H2 migration lock table of ${historyTable.value} could not be prepared; check that the schema $it exists"
                    } ?: "The H2 migration lock table could not be prepared"
                throw lockFailure(subject, second)
            }
        }
    }

    private fun createAndSeed(
        jdbc: Connection,
        lockTable: String,
    ) {
        jdbc.createStatement().use { it.execute("CREATE TABLE IF NOT EXISTS $lockTable (id INT PRIMARY KEY)") }
        // A plain read does not wait for the row lock of a runner that holds the lock; an insert that hits the key would.
        val seeded =
            jdbc.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM $lockTable").use { rows -> rows.next() && rows.getInt(1) > 0 }
            }
        if (seeded) return
        try {
            jdbc.createStatement().use { it.execute("INSERT INTO $lockTable (id) VALUES (1)") }
        } catch (failure: SQLException) {
            if (failure.sqlState != DUPLICATE_KEY) throw failure
        }
    }

    private fun tryLockRow(
        jdbc: Connection,
        lockTable: String,
    ): Boolean =
        try {
            jdbc.createStatement().use { statement ->
                statement.executeQuery("SELECT id FROM $lockTable WHERE id = 1 FOR UPDATE NOWAIT").use { rows ->
                    check(rows.next()) { "The row of the H2 migration lock table is missing" }
                }
            }
            true
        } catch (failure: SQLException) {
            if (Thread.interrupted()) throw InterruptedException("Interrupted while waiting for the H2 migration lock")
            if (failure.sqlState == LOCK_TIMEOUT_STATE || failure.errorCode == LOCK_TIMEOUT_CODE) {
                jdbc.rollback()
                false
            } else {
                throw lockFailure("The H2 migration lock could not be taken", failure)
            }
        }

    private class Session(
        val jdbc: Connection,
        val originalAutoCommit: Boolean,
        val closeConnection: () -> Unit,
    )

    /** The [MigrationLockFactory] that hands out an [H2MigrationLock] and does not touch the database yet. */
    object Factory : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = H2MigrationLock(database, historyTable)
    }

    internal companion object {
        /** The suffix of the lock table; the schema drift check of the testing module ignores `<history table>` plus this. */
        const val LOCK_TABLE_SUFFIX = "_lock"
        private const val VALID_CHECK_SECONDS = 5
        private const val SESSION_NOT_CLOSED = "The H2 migration lock session could not be closed"
        private const val DUPLICATE_KEY = "23505"
        private const val LOCK_TIMEOUT_STATE = "HYT00"
        private const val LOCK_TIMEOUT_CODE = 50200
    }
}
