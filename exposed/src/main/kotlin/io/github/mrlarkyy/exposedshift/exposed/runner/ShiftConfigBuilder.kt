package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import java.sql.Connection
import java.time.Duration
import java.time.Instant

private val DEFAULT_LOCK_TIMEOUT = Duration.ofMinutes(5)
private val MAX_LOCK_TIMEOUT = Duration.ofHours(24)
private const val DEFAULT_HISTORY_TABLE = "schema_history"
private const val DEFAULT_APPLIED_BY = "exposed-shift"
private const val DEFAULT_BASELINE_DESCRIPTION = "baseline"

/**
 * Configures a [Shift]. The builder is only valid inside the block of [Shift.configure]; any use after that block
 * ended throws [IllegalStateException]. It is not thread-safe.
 *
 * ```
 * Shift.configure(database, registry) {
 *     historyTable = "my_schema_history"
 *     appliedBy = "deploy"
 *     baseline("5", "existing schema")
 * }
 * ```
 */
public class ShiftConfigBuilder internal constructor() {
    private var closed = false
    private var baselineConfig: Migration? = null

    /**
     * The name of the history table: 1 to 48 characters of `[a-z_][a-z0-9_]*`. The default is `schema_history`.
     * The name may be qualified as `schema.table` to keep the history in another schema (on MySQL and MariaDB, another
     * database); the schema part has 1 to 63 characters of the same charset, must already exist and is never created.
     * SQLite does not support a schema-qualified history table: `migrate` and `repair` throw [IllegalStateException].
     * On H2 a qualified name whose table part is an SQL keyword is refused when the lock is taken, because H2 would
     * address another table than the unqualified name.
     * An invalid name makes [Shift.configure] throw [IllegalArgumentException].
     */
    public var historyTable: String = DEFAULT_HISTORY_TABLE
        set(value) {
            checkOpen()
            field = value
        }

    /**
     * The text stored as `applied_by` in the history rows this runner writes: not blank, at most 100 characters,
     * no control or invisible characters. The default is `exposed-shift`. An invalid text makes [Shift.configure]
     * throw [IllegalArgumentException].
     */
    public var appliedBy: String = DEFAULT_APPLIED_BY
        set(value) {
            checkOpen()
            field = value
        }

    /**
     * How long [Shift.migrate] waits for the migration lock before it gives up with a [MigrationLockException]:
     * more than zero and at most 24 hours. The default is 5 minutes. An invalid value makes [Shift.configure] throw
     * [IllegalArgumentException].
     *
     * ```
     * Shift.configure(database, registry) { lockTimeout = Duration.ofSeconds(30) }
     * ```
     */
    public var lockTimeout: Duration = DEFAULT_LOCK_TIMEOUT
        set(value) {
            checkOpen()
            field = value
        }

    /**
     * How a SQLite database opens the connection of its migration lock; ignored on every other database. The lock
     * is an exclusive transaction on a small file next to the database, `<database file>-shift.lock`, held on a
     * connection of its own. The function gets the JDBC URL of that file, `jdbc:sqlite:<path>-shift.lock`, and returns
     * an open connection to it, which the lock closes when it is released. By default the connection comes from
     * `DriverManager.getConnection`, which finds no driver ("No suitable driver") in a host that deregisters its JDBC
     * drivers, as some plugin and application servers do after start-up. Supply the driver directly there:
     *
     * ```
     * Shift.configure(database, registry) {
     *     sqliteLockConnection = { url -> org.sqlite.JDBC().connect(url, java.util.Properties()) }
     * }
     * ```
     */
    public var sqliteLockConnection: ((url: String) -> Connection)? = null
        set(value) {
            checkOpen()
            field = value
        }

    /** Replaces the lock of the database's dialect; a seam for tests. */
    internal var lockFactory: MigrationLockFactory? = null

    /**
     * Declares that a database without a history table of exposed-shift starts at [version]: the first run records
     * a baseline row and ignores every migration up to and including that version. The run is refused if the
     * history already holds migration rows, or a baseline at another version.
     *
     * ```
     * baseline("5", "schema created by hand")
     * ```
     *
     * @param version the version of the existing schema, in the syntax of migration versions.
     * @param description what the baseline stands for, following the rules of a migration description.
     * @throws IllegalArgumentException if [version] or [description] is invalid.
     * @throws IllegalStateException if the builder is used after [Shift.configure] returned.
     */
    public fun baseline(
        version: String,
        description: String = DEFAULT_BASELINE_DESCRIPTION,
    ) {
        checkOpen()
        baselineConfig = BaselineMigration.of(MigrationVersion.parse(version), description)
    }

    internal fun seal(): ShiftConfig {
        checkOpen()
        closed = true
        val table = HistoryTableName.of(historyTable)
        try {
            HistoryEntry(1, PROBE, appliedBy, Instant.EPOCH, 0, true)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid appliedBy: ${e.message?.substringAfter("rank 1: ")}", e)
        }
        require(!lockTimeout.isNegative && !lockTimeout.isZero && lockTimeout <= MAX_LOCK_TIMEOUT) {
            "Invalid lockTimeout: $lockTimeout, it must be more than zero and at most $MAX_LOCK_TIMEOUT"
        }
        return ShiftConfig(table, appliedBy, baselineConfig, lockTimeout, lockFactory, sqliteLockConnection)
    }

    private fun checkOpen() {
        check(!closed) { "The configuration is already built, its builder cannot be used any more" }
    }

    private companion object {
        val PROBE = Migration(MigrationVersion.parse("1"), "probe", MigrationKind.SQL, MigrationChecksum.ofText("probe"))
    }
}
