package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.security.MessageDigest
import kotlin.time.Duration

private const val NAME_PREFIX = "exposed_shift"
private const val MAX_NAME_LENGTH = 64
private const val HASH_BYTES = 16
private val READABLE = Regex("[A-Za-z0-9_$]+")

/**
 * A MySQL or MariaDB named lock (`GET_LOCK`) on a connection of its own. The name comes from the database of the
 * history table and its table name, so runners on the same history table exclude each other and others do not wait. The
 * database is the qualifier of a qualified name and the current database otherwise, so a qualifier that names the
 * current database gives the name of the unqualified name.
 *
 * The lock is polled with a zero timeout, so waiting never blocks in the server and stays interruptible.
 */
internal class MysqlNamedLock(
    private val dialectName: String,
    private val database: Database,
    private val historyTable: HistoryTableName,
) : MigrationLock {
    private var connection: LockConnection? = null
    private var name = ""

    override fun acquire(timeout: Duration): Boolean {
        check(connection == null) { "The lock is already held" }
        val opened = LockConnection.open(database, dialectName, historyTable)
        try {
            val schema =
                historyTable.schema
                    ?: opened.query("SELECT DATABASE()") { rows -> if (rows.next()) rows.getString(1) else null }
                    ?: throw IllegalStateException(
                        "The current database is not set on $dialectName (history table ${historyTable.value})",
                    )
            val candidate = lockName(schema, historyTable.table)
            val held =
                pollUntil(timeout) {
                    val answer =
                        opened.query("SELECT GET_LOCK(?, 0)", candidate) { rows ->
                            if (!rows.next()) {
                                null
                            } else {
                                rows.getInt(1).takeUnless { rows.wasNull() }
                            }
                        }
                    check(answer == 0 || answer == 1) {
                        "The server could not take the named lock on $dialectName (history table ${historyTable.value})"
                    }
                    answer == 1
                }
            if (!held) {
                opened.closeQuietly()
                return false
            }
            name = candidate
            connection = opened
            return true
        } catch (failure: Throwable) {
            opened.closeQuietly()
            throw failure
        }
    }

    override fun ensureHeld(): Boolean {
        val held = connection ?: return false
        return try {
            held.query("SELECT IS_USED_LOCK(?) = CONNECTION_ID()", name) { rows -> rows.next() && rows.getBoolean(1) }
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun release() {
        val held = checkNotNull(connection) { "release called while the lock is not held" }
        connection = null
        try {
            val released = held.query("SELECT RELEASE_LOCK(?)", name) { rows -> rows.next() && rows.getInt(1) == 1 }
            check(released) { "The named lock was not held at release on $dialectName (history table ${historyTable.value})" }
        } catch (failure: Throwable) {
            held.abortQuietly()
            throw failure
        }
        held.closeQuietly()
    }

    /** The [MigrationLockFactory] that hands out [MysqlNamedLock] for the database system called [dialectName]. */
    class Factory(
        private val dialectName: String,
    ) : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = MysqlNamedLock(dialectName, database, historyTable)
    }
}

/**
 * The lock name of a history table. A name made of plain characters that fits the server limit of 64 characters is
 * readable: `exposed_shift.<database>.<table>`. Any other is `exposed_shift#` and 32 hex digits of SHA-256 over
 * [database] and [table]. The derivation is fixed; changing it would let old and new runners migrate at the same time.
 */
internal fun lockName(
    database: String,
    table: String,
): String {
    val readable = "$NAME_PREFIX.$database.$table"
    if (READABLE.matches(database) && READABLE.matches(table) && readable.length <= MAX_NAME_LENGTH) return readable
    val digest =
        MessageDigest
            .getInstance("SHA-256")
            .digest("$database\u0000$table".toByteArray(Charsets.UTF_8))
    return "$NAME_PREFIX#" + digest.take(HASH_BYTES).joinToString("") { "%02x".format(it) }
}
