package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MysqlNamedLock
import io.github.mrlarkyy.exposedshift.exposed.lock.PostgresAdvisoryLock
import io.github.mrlarkyy.exposedshift.exposed.lock.UnguardedMigrationLock
import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.jdbc.Database

/** Chooses the [MigrationDialect] of a database. */
internal object MigrationDialects {
    /** Dialects without a database lock of their own use this until theirs exists. */
    private val unguarded = UnguardedMigrationLock.Factory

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
     * SQLite is refused until its multi-statement scripts are proven.
     */
    fun of(dialect: DatabaseDialect): MigrationDialect =
        when (dialect) {
            is MariaDBDialect -> JdbcMigrationDialect("MariaDB", transactionalDdl = false, lockFactory = MysqlNamedLock.Factory("MariaDB"))
            is MysqlDialect -> JdbcMigrationDialect("MySQL", transactionalDdl = false, lockFactory = MysqlNamedLock.Factory("MySQL"))
            is PostgreSQLDialect -> JdbcMigrationDialect("PostgreSQL", transactionalDdl = true, lockFactory = PostgresAdvisoryLock.Factory)
            is SQLiteDialect -> throw IllegalStateException("SQLite is not supported yet")
            is H2Dialect -> JdbcMigrationDialect("H2", transactionalDdl = false, lockFactory = unguarded)
            else -> throw IllegalStateException("The database dialect ${dialect.name} is not supported")
        }
}
