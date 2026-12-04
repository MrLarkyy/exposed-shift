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

    /** Creates the lock that keeps two runners from migrating the same database at once. */
    val lockFactory: MigrationLockFactory

    /** Runs [sql], which may hold several statements, in [tx]. */
    fun executeScript(
        tx: JdbcTransaction,
        sql: String,
    )
}
