package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import io.github.mrlarkyy.exposedshift.exposed.lock.SqliteMigrationLock
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.sql.Connection

/** The [MigrationDialect] of SQLite: DDL is transactional, and a script may hold several statements. */
internal object SqliteMigrationDialect : MigrationDialect {
    override val name: String = "SQLite"
    override val transactionalDdl: Boolean = true
    override val lockFactory: MigrationLockFactory = SqliteMigrationLock.Factory
    override val historyTableOptions: String? = null
    override val qualifiedHistoryProbe: Boolean = false
    override val upperCaseIdentifiers: Boolean = false
    override val historySchemas: Boolean = false

    override fun executeScript(
        tx: JdbcTransaction,
        sql: String,
    ) {
        val connection =
            checkNotNull(tx.connection.connection as? Connection) {
                "The $name connection is not a java.sql.Connection"
            }
        // sqlite-jdbc's execute prepares only the first statement; executeUpdate runs the whole script.
        connection.createStatement().use { it.executeUpdate(sql) }
    }
}
