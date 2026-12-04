package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.jdbc.Database
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mariadb.MariaDBContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID

/**
 * Connects Exposed to a [TestDatabase].
 *
 * Each container (one per [TestServer], oldest and newest of each server) starts at most once per test JVM, on first use, and is stopped by Testcontainers when the JVM ends.
 * Containers are shared by all tests in the JVM and never reset, so tests must use their own table names. H2 gives a
 * fresh in-memory database per call; SQLite uses the file `smoke.db` in the given work directory.
 */
public object TestDatabases {
    private val identifier = Regex("[A-Za-z0-9_]+")

    /** One lazy container per server version: a fixed set of six entries, started on first use. */
    private val containers: Map<TestServer, Lazy<JdbcDatabaseContainer<*>>> =
        TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB).associateWith { server ->
            lazy { startContainer(server) }
        }

    // MariaDB gets sslMode=disable: the driver's default TLS fails against mariadb:10.11, which starts without TLS.
    private fun startContainer(server: TestServer): JdbcDatabaseContainer<*> {
        val container: JdbcDatabaseContainer<*> =
            when (server.database) {
                TestDatabase.POSTGRESQL -> PostgreSQLContainer(server.image)
                TestDatabase.MYSQL -> MySQLContainer(server.image)
                else -> MariaDBContainer(server.image).withUrlParam("sslMode", "disable")
            }
        return container.also { it.start() }
    }

    private fun container(server: TestServer): JdbcDatabaseContainer<*> = containers.getValue(server).value

    private fun driver(database: TestDatabase): String =
        when (database) {
            TestDatabase.POSTGRESQL -> "org.postgresql.Driver"
            TestDatabase.MYSQL -> "com.mysql.cj.jdbc.Driver"
            TestDatabase.MARIADB -> "org.mariadb.jdbc.Driver"
            else -> throw IllegalArgumentException("$database does not run as a server")
        }

    /** Opens a connection to [database] after [DockerGate.check]; servers run in their newest version, [workDir] holds the SQLite file. */
    public fun connect(
        database: TestDatabase,
        workDir: Path,
    ): Database =
        when (database) {
            TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB -> connect(TestServer(database, ServerVersion.NEWEST))
            TestDatabase.SQLITE -> connectSqlite(workDir)
            TestDatabase.H2 -> connectH2()
        }

    /** Opens a connection to the shared database of [server] after [DockerGate.check]. */
    public fun connect(server: TestServer): Database {
        DockerGate.check(server.database)
        return connect(container(server), driver(server.database))
    }

    /** Like [connectNewDatabase] with [server] in its newest version. */
    public fun connectNewDatabase(
        database: TestDatabase,
        name: String,
    ): Database = connectNewDatabase(TestServer(database, ServerVersion.NEWEST), name)

    /**
     * Creates the database [name] on [server] and opens a connection to it. [name] must be a plain identifier and
     * unused, because the container is shared and never reset.
     *
     * @param allowMultiQueries lets the connection send several statements at once (MySQL and MariaDB only).
     * @param charset the character set of the new database (MySQL and MariaDB only), a plain identifier; null keeps
     *   the server default.
     */
    public fun connectNewDatabase(
        server: TestServer,
        name: String,
        allowMultiQueries: Boolean = false,
        charset: String? = null,
    ): Database {
        DockerGate.check(server.database)
        require(name.matches(identifier)) { "The database name must be a plain identifier" }
        require(charset == null || charset.matches(identifier)) { "The character set must be a plain identifier" }
        val isPostgres = server.database == TestDatabase.POSTGRESQL
        require(!isPostgres || (charset == null && !allowMultiQueries)) {
            "charset and allowMultiQueries apply to MySQL and MariaDB only, not to ${server.database}"
        }
        val container = container(server)
        // The container's user may only use its own database; the MySQL root account shares its password.
        val adminUser = if (isPostgres) container.username else "root"
        DriverManager.getConnection(container.jdbcUrl, adminUser, container.password).use { admin ->
            val create =
                when {
                    isPostgres -> "CREATE DATABASE \"$name\""
                    charset != null -> "CREATE DATABASE `$name` CHARACTER SET $charset"
                    else -> "CREATE DATABASE `$name`"
                }
            admin.createStatement().use { it.execute(create) }
        }
        val authorityEnd = container.jdbcUrl.indexOf('/', container.jdbcUrl.indexOf("//") + 2)
        check(authorityEnd >= 0 && container.jdbcUrl.startsWith("/${container.databaseName}", authorityEnd)) {
            "The container JDBC URL has no /${container.databaseName} database path after host and port"
        }
        var url =
            container.jdbcUrl.substring(0, authorityEnd) + "/$name" +
                container.jdbcUrl.substring(authorityEnd + 1 + container.databaseName.length)
        if (allowMultiQueries) url += (if ('?' in url) "&" else "?") + "allowMultiQueries=true"
        return Database.connect(url = url, driver = driver(server.database), user = adminUser, password = container.password)
    }

    private fun connectSqlite(workDir: Path): Database {
        val file = workDir.resolve("smoke.db")
        return Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
    }

    private fun connectH2(): Database {
        val name = UUID.randomUUID()
        return Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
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
