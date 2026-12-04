package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException

/**
 * The database connection a session-level lock lives on. It is opened for one lock, used by one thread, and kept
 * from acquire to release, because the lock belongs to the session.
 *
 * A failure is thrown as [IllegalStateException] that names [dialectName], [historyTable], the SQLState and the class
 * of the driver exception's cause, never the driver message, which may hold host names or credentials; the driver
 * exception is not kept as the cause.
 */
internal class LockConnection private constructor(
    private val connection: Connection,
    private val dialectName: String,
    private val historyTable: HistoryTableName,
) {
    /**
     * Runs [sql] with the bind [parameters] and hands the result to [read].
     *
     * @throws IllegalStateException if the statement fails.
     */
    fun <T> query(
        sql: String,
        vararg parameters: Any,
        read: (ResultSet) -> T,
    ): T =
        wrap("the lock statement failed") {
            connection.prepareStatement(sql).use { statement ->
                parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.executeQuery().use(read)
            }
        }

    /** Tears the session down so that the server drops every lock on it; never throws. */
    fun abortQuietly() {
        try {
            connection.abort(Runnable::run)
        } catch (_: SQLException) {
            // the connection is dropped on a best-effort basis, the caller reports the original failure
        }
        try {
            connection.close()
        } catch (_: SQLException) {
            // already aborted
        }
    }

    /** Closes the connection after a failed acquire and keeps the failure that caused it; never throws. */
    fun closeQuietly() {
        try {
            connection.close()
        } catch (_: SQLException) {
            // the failure that led here is the one worth reporting
        }
    }

    private fun <T> wrap(
        what: String,
        action: () -> T,
    ): T =
        try {
            action()
        } catch (failure: SQLException) {
            throw IllegalStateException(
                "$what on $dialectName (history table ${historyTable.value}, ${describe(failure)})",
            )
        }

    companion object {
        private fun describe(failure: SQLException): String {
            val state = "SQLState ${failure.sqlState ?: "unknown"}"
            val cause = failure.cause ?: return state
            return "$state, cause ${cause.javaClass.name}"
        }

        /**
         * Opens an autocommit connection for a lock on [database].
         *
         * @throws IllegalStateException if no connection can be opened.
         */
        fun open(
            database: Database,
            dialectName: String,
            historyTable: HistoryTableName,
        ): LockConnection {
            val opened =
                try {
                    database.connector().connection
                } catch (failure: SQLException) {
                    throw IllegalStateException(
                        "Could not open the lock connection on $dialectName (history table ${historyTable.value}, " +
                            "${describe(failure)})",
                    )
                }
            val connection =
                opened as? Connection
                    ?: throw IllegalStateException(
                        "The lock connection on $dialectName (history table ${historyTable.value}) is not a JDBC connection",
                    )
            val lockConnection = LockConnection(connection, dialectName, historyTable)
            try {
                connection.autoCommit = true
            } catch (failure: SQLException) {
                lockConnection.closeQuietly()
                throw IllegalStateException(
                    "Could not prepare the lock connection on $dialectName (history table ${historyTable.value}, " +
                        "SQLState ${failure.sqlState ?: "unknown"})",
                )
            }
            return lockConnection
        }
    }
}
