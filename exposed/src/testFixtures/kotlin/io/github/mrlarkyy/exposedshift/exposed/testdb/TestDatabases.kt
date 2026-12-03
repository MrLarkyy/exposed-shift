package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.jdbc.Database
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Path
import java.util.UUID

/**
 * Connects Exposed to a [TestDatabase].
 *
 * Each container starts at most once per test JVM, on first use, and is stopped by Testcontainers when the JVM ends.
 */
public object TestDatabases {
    private val postgres: JdbcDatabaseContainer<*> by lazy {
        PostgreSQLContainer("postgres:17-alpine").also { it.start() }
    }
    private val mysql: JdbcDatabaseContainer<*> by lazy {
        MySQLContainer("mysql:8.4").also { it.start() }
    }
    private val mariadb: JdbcDatabaseContainer<*> by lazy {
        MariaDBContainer("mariadb:11.4").also { it.start() }
    }

    /** Opens a connection to [database] after [DockerGate.check]; [workDir] holds the SQLite file. */
    public fun connect(
        database: TestDatabase,
        workDir: Path,
    ): Database {
        DockerGate.check(database)
        return when (database) {
            TestDatabase.POSTGRESQL -> connect(postgres, "org.postgresql.Driver")
            TestDatabase.MYSQL -> connect(mysql, "com.mysql.cj.jdbc.Driver")
            TestDatabase.MARIADB -> connect(mariadb, "org.mariadb.jdbc.Driver")
            TestDatabase.SQLITE -> connectSqlite(workDir)
            TestDatabase.H2 -> connectH2()
        }
    }

    private fun connectSqlite(workDir: Path): Database {
        val file = workDir.resolve("smoke.db")
        return Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
    }

    private fun connectH2(): Database {
        val name = UUID.randomUUID()
        return Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
    }

    /** The JDBC URL of the container of [database], starting it if needed; `null` for in-process databases. */
    public fun containerJdbcUrl(database: TestDatabase): String? {
        DockerGate.check(database)
        return when (database) {
            TestDatabase.POSTGRESQL -> postgres.jdbcUrl
            TestDatabase.MYSQL -> mysql.jdbcUrl
            TestDatabase.MARIADB -> mariadb.jdbcUrl
            TestDatabase.SQLITE, TestDatabase.H2 -> null
        }
    }

    private fun connect(
        container: JdbcDatabaseContainer<*>,
        driver: String,
    ): Database =
        Database.connect(
            url = container.jdbcUrl,
            driver = driver,
            user = container.username,
            password = container.password,
        )
}
