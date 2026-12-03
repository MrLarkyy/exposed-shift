package io.github.mrlarkyy.exposedshift.exposed.dialect

import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.jdbc.Database

/** Chooses the [MigrationDialect] of a database. */
internal object MigrationDialects {
    /**
     * Resolves the dialect of [database].
     *
     * @throws IllegalStateException if the database system is not supported; the message names the dialect, never the URL.
     */
    fun of(database: Database): MigrationDialect = of(database.dialect)

    /** Maps an Exposed [dialect] by its type. [MariaDBDialect] is checked before [MysqlDialect], which it may extend. */
    fun of(dialect: DatabaseDialect): MigrationDialect =
        when (dialect) {
            is MariaDBDialect -> JdbcMigrationDialect("MariaDB", transactionalDdl = false)
            is MysqlDialect -> JdbcMigrationDialect("MySQL", transactionalDdl = false)
            is PostgreSQLDialect -> JdbcMigrationDialect("PostgreSQL", transactionalDdl = true)
            is SQLiteDialect -> JdbcMigrationDialect("SQLite", transactionalDdl = true)
            is H2Dialect -> JdbcMigrationDialect("H2", transactionalDdl = false)
            else -> throw IllegalStateException("The database dialect ${dialect.name} is not supported")
        }
}
