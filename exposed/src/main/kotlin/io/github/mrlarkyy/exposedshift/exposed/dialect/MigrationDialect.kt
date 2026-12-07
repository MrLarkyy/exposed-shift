package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/** What the runner needs to know about, and do differently for, one database system. */
internal interface MigrationDialect {
    /** The name of the database system, safe to show in messages: it never contains the URL. */
    val name: String

    /** Whether the database rolls back schema changes (DDL) together with the rest of a failed transaction. */
    val transactionalDdl: Boolean

    /**
     * Table options appended to the `CREATE TABLE` of a new history table; `null` keeps the database default.
     * Never applied to a table that already exists.
     */
    val historyTableOptions: String?

    /**
     * Whether the database resolves an unqualified table name through a search path, so that the no-op check must
     * qualify the history table with the current schema to read the history of that schema.
     */
    val qualifiedHistoryProbe: Boolean

    /** Whether an unquoted identifier is folded to upper case; only meaningful with [qualifiedHistoryProbe]. */
    val upperCaseIdentifiers: Boolean

    /**
     * Whether the history table may be schema-qualified (`schema.table`); on MySQL and MariaDB the qualifier is the
     * database. `false` where a schema-qualified history table is not supported (SQLite), which refuses a qualified
     * name when a run starts.
     */
    val historySchemas: Boolean

    /** Creates the lock that keeps two runners from migrating the same database at once. */
    val lockFactory: MigrationLockFactory

    /**
     * Refuses a script the dialect cannot run, before anything is written or run; the default accepts every script.
     * MySQL and MariaDB split the script here, so a malformed `DELIMITER` command, a string or comment that is never
     * closed in a script that uses `DELIMITER`, or too many statements is refused; a well-formed `DELIMITER` is accepted.
     *
     * @throws IllegalArgumentException with a message that says what to change; a [ScriptSyntaxException] when the
     * problem has a line in the script.
     */
    fun checkScript(sql: String) {}

    /**
     * Runs [sql], which may hold several statements, in [tx]. When a dialect runs the script statement by statement, the
     * failure carries a [FailingStatement] as a suppressed exception.
     */
    fun executeScript(
        tx: JdbcTransaction,
        sql: String,
    )
}
