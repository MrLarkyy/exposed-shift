package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class DatabaseSmokeIntegrationTest {
    @TempDir
    lateinit var workDir: Path

    @ParameterizedTest
    @MethodSource("targets")
    fun `runs a statement and detects the dialect`(target: SmokeTarget) {
        assertExposedCoreVersion()
        val db = target.server?.let { TestDatabases.connect(it) } ?: TestDatabases.connect(target.database, workDir)
        val (result, dialectName) =
            transaction(db) {
                val selected =
                    exec("SELECT 1") { rs ->
                        rs.next()
                        rs.getInt(1)
                    }
                selected to db.dialect.name
            }
        assertEquals(1, result)
        assertEquals(target.database.expectedDialectName, dialectName)
    }

    @ParameterizedTest
    @MethodSource("servers")
    fun `runs the declared server version`(server: TestServer) {
        val db = TestDatabases.connect(server)
        val (major, minor) =
            transaction(db) {
                val metadata = (connection.connection as Connection).metaData
                metadata.databaseMajorVersion to metadata.databaseMinorVersion
            }
        val declared = server.tag.split('.')
        assertEquals(declared[0].toInt(), major, "Major version of the $server container")
        if (declared.size > 1) assertEquals(declared[1].toInt(), minor, "Minor version of the $server container")
    }

    @Test
    fun `reuses the container across connections`() {
        val first = TestDatabases.connect(TestDatabase.POSTGRESQL, workDir)
        val second = TestDatabases.connect(TestDatabase.POSTGRESQL, workDir)
        assertEquals(first.url, second.url)
    }

    /** A database under test; [server] is set for the containerised ones. */
    data class SmokeTarget(
        val database: TestDatabase,
        val server: TestServer? = null,
    ) {
        override fun toString(): String = server?.toString() ?: database.name
    }

    companion object {
        private val serverKinds = arrayOf(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)

        @JvmStatic
        fun servers(): List<TestServer> = TestServer.all(*serverKinds)

        @JvmStatic
        fun targets(): List<SmokeTarget> =
            listOf(SmokeTarget(TestDatabase.SQLITE), SmokeTarget(TestDatabase.H2)) +
                servers().map { SmokeTarget(it.database, it) }
    }
}
