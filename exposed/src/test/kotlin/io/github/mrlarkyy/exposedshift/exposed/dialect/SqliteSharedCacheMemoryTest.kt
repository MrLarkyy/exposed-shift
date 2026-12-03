package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.versions
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A named in-memory SQLite database with shared cache lives as long as one connection stays open. The runner has no
 * lock there, so these runs are sequential; two concurrent runs are not supported.
 */
class SqliteSharedCacheMemoryTest {
    private val registry = MigrationRegistry.build { sql("db/shift-run") }

    private fun <T> withSharedMemory(block: (Database) -> T): T {
        val url = "jdbc:sqlite:file:shift_${UUID.randomUUID()}?mode=memory&cache=shared"
        DriverManager.getConnection(url).use {
            return block(Database.connect(url, driver = "org.sqlite.JDBC"))
        }
    }

    @Test
    fun `migrations apply once and a second run applies nothing`() {
        withSharedMemory { database ->
            val first = Shift.configure(database, registry).migrate()
            assertEquals(listOf("1", "2"), versions(first.applied))
            val second = Shift.configure(database, registry).migrate()
            assertTrue(second.applied.isEmpty())
            assertEquals(listOf("1", "2"), versions(second.skipped))
            assertEquals(listOf(1, 2), history(database).map { it.installedRank })
        }
    }
}
