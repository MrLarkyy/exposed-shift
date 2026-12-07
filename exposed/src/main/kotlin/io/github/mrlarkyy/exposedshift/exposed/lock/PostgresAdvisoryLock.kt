package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.time.Duration

private const val DIALECT = "PostgreSQL"
private const val KEY_SALT = "exposed-shift/lock/v1"

/**
 * A PostgreSQL session-level advisory lock on a connection of its own. The key comes from the schema of the history
 * table and its table name, so runners on the same history table exclude each other and others do not wait. The schema
 * is the qualifier of a qualified name and the current schema otherwise, so a qualifier that names the current schema
 * gives the key of the unqualified name.
 *
 * The lock is polled with `pg_try_advisory_lock`, so waiting never blocks in the server and stays interruptible.
 */
internal class PostgresAdvisoryLock(
    private val database: Database,
    private val historyTable: HistoryTableName,
) : MigrationLock {
    private var connection: LockConnection? = null
    private var key = 0L

    override fun acquire(timeout: Duration): Boolean {
        check(connection == null) { "The lock is already held" }
        val opened = LockConnection.open(database, DIALECT, historyTable)
        try {
            val schema =
                historyTable.schema
                    ?: opened.query("SELECT current_schema()") { rows -> if (rows.next()) rows.getString(1) else null }
                    ?: throw IllegalStateException(
                        "The current schema is not set on $DIALECT (history table ${historyTable.value})",
                    )
            val candidate = advisoryKey(schema, historyTable.table)
            val held =
                pollUntil(timeout) {
                    opened.query("SELECT pg_try_advisory_lock(?)", candidate) { rows -> rows.next() && rows.getBoolean(1) }
                }
            if (!held) {
                opened.closeQuietly()
                return false
            }
            key = candidate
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
            held.query(
                "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype = 'advisory' AND pid = pg_backend_pid() " +
                    "AND granted AND classid::bigint = ? AND objid::bigint = ? AND objsubid = 1)",
                key ushr Int.SIZE_BITS,
                key and LOW_WORD,
            ) { rows -> rows.next() && rows.getBoolean(1) }
        } catch (_: IllegalStateException) {
            false
        }
    }

    override fun release() {
        val held = checkNotNull(connection) { "release called while the lock is not held" }
        connection = null
        try {
            val unlocked = held.query("SELECT pg_advisory_unlock(?)", key) { rows -> rows.next() && rows.getBoolean(1) }
            check(unlocked) { "The advisory lock was not held at release on $DIALECT (history table ${historyTable.value})" }
        } catch (failure: Throwable) {
            held.abortQuietly()
            throw failure
        }
        held.closeQuietly()
    }

    /** The [MigrationLockFactory] that hands out [PostgresAdvisoryLock]. */
    object Factory : MigrationLockFactory {
        override fun create(
            database: Database,
            historyTable: HistoryTableName,
        ): MigrationLock = PostgresAdvisoryLock(database, historyTable)
    }

    private companion object {
        const val LOW_WORD = 0xFFFFFFFFL
    }
}

/**
 * The advisory lock key of a history table: the first eight bytes of SHA-256 over a versioned salt, [schema] and
 * [table], read as a signed 64-bit number. The derivation is fixed; changing it would let old and new runners migrate
 * at the same time.
 */
internal fun advisoryKey(
    schema: String,
    table: String,
): Long {
    val digest =
        MessageDigest
            .getInstance("SHA-256")
            .digest("$KEY_SALT\u0000$schema\u0000$table".toByteArray(Charsets.UTF_8))
    return ByteBuffer.wrap(digest).long
}
