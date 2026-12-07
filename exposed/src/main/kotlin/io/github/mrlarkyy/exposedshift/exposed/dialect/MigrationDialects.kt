package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.H2MigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.MysqlNamedLock
import io.github.mrlarkyy.exposedshift.exposed.lock.PostgresAdvisoryLock
import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.jdbc.Database

private const val MYSQL_HISTORY_TABLE_OPTIONS = "CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"

/** Chooses the [MigrationDialect] of a database. */
internal object MigrationDialects {
    /**
     * Resolves the dialect of [database].
     *
     * @throws IllegalStateException if the database system is not supported; the message names the dialect, never the URL.
     */
    fun of(database: Database): MigrationDialect {
        val dialect =
            try {
                database.dialect
            } catch (_: IllegalStateException) {
                // Exposed's own message for an unregistered database type may contain the JDBC URL, so it is not kept as the cause.
                // The vendor lookup can fail the same way, so its failure must not escape from here.
                val vendor = runCatching { database.vendor }.getOrNull()
                throw IllegalStateException(
                    if (vendor == null) "The database type is not supported" else "The database type $vendor is not supported",
                )
            }
        return of(dialect)
    }

    /**
     * Maps an Exposed [dialect] by its type. [MariaDBDialect] is checked before [MysqlDialect], which it may extend.
     */
    fun of(dialect: DatabaseDialect): MigrationDialect =
        when (dialect) {
            is MariaDBDialect -> mysqlFamily("MariaDB")
            is MysqlDialect -> mysqlFamily("MySQL")
            is PostgreSQLDialect -> POSTGRESQL
            is SQLiteDialect -> SqliteMigrationDialect
            is H2Dialect -> H2
            else -> throw IllegalStateException("The database dialect ${dialect.name} is not supported")
        }

    private val POSTGRESQL: MigrationDialect =
        JdbcMigrationDialect(
            "PostgreSQL",
            transactionalDdl = true,
            lockFactory = PostgresAdvisoryLock.Factory,
            qualifiedHistoryProbe = true,
        )

    private val H2: MigrationDialect =
        JdbcMigrationDialect(
            "H2",
            transactionalDdl = false,
            lockFactory = H2MigrationLock.Factory,
            qualifiedHistoryProbe = true,
            upperCaseIdentifiers = true,
        )

    private fun mysqlFamily(name: String): MigrationDialect =
        JdbcMigrationDialect(
            name,
            transactionalDdl = false,
            lockFactory = MysqlNamedLock.Factory(name),
            historyTableOptions = MYSQL_HISTORY_TABLE_OPTIONS,
            splitter = MysqlStatementSplitter::split,
        )
}
