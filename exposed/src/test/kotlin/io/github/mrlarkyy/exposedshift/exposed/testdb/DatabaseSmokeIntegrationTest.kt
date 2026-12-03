package io.github.mrlarkyy.exposedshift.exposed.testdb

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class DatabaseSmokeIntegrationTest {
    @TempDir
    lateinit var workDir: Path

    @ParameterizedTest
    @EnumSource(TestDatabase::class)
    fun `runs a statement and detects the dialect`(database: TestDatabase) {
        assertExposedCoreVersion()
        val db = TestDatabases.connect(database, workDir)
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
        assertEquals(database.expectedDialectName, dialectName)
    }

    @Test
    fun `reuses the container across connections`() {
        val first = TestDatabases.containerJdbcUrl(TestDatabase.POSTGRESQL)
        TestDatabases.connect(TestDatabase.POSTGRESQL, workDir)
        assertEquals(first, TestDatabases.containerJdbcUrl(TestDatabase.POSTGRESQL))
    }
}
