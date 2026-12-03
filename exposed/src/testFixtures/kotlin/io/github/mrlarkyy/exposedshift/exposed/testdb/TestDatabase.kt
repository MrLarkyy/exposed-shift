package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect

/**
 * A database the integration tests run against.
 *
 * @property needsDocker whether the database runs in a container.
 * @property expectedDialectName the name Exposed reports for the dialect it detects on this database.
 */
public enum class TestDatabase(
    public val needsDocker: Boolean,
    public val expectedDialectName: String,
) {
    POSTGRESQL(true, PostgreSQLDialect.dialectName),
    MYSQL(true, MysqlDialect.dialectName),
    MARIADB(true, MariaDBDialect.dialectName),
    SQLITE(false, SQLiteDialect.dialectName),
    H2(false, H2Dialect.dialectName),
}
