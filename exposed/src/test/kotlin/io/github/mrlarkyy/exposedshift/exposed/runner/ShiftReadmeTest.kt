package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftReadmeTest {
    private object Items : Table("items") {
        val id = integer("id")
    }

    private object Users : Table("users") {
        val id = integer("id")
    }

    private object CustomHistory : Table("my_schema_history")

    private object DefaultHistory : Table("schema_history")

    @Test
    fun `the quick start example is the one shown and it runs`() {
        // readme:quick-start
        val database = Database.connect("jdbc:h2:mem:app;DB_CLOSE_DELAY=-1")
        val registry = MigrationRegistry.build { sql("db/migration") }
        val result = Shift.configure(database, registry).migrate()
        println("Applied ${result.applied.size} migrations")
        // readme:end

        assertEquals(listOf("1"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { Users.exists() })
    }

    @Test
    fun `the running example is the one shown and it runs`() {
        val database = newDatabase()

        // readme:running
        val registry = MigrationRegistry.build { sql("db/migration") }
        val result = Shift.configure(database, registry).migrate()
        println("Applied ${result.applied.size} migrations")
        // readme:end

        assertEquals(listOf("1"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { Users.exists() })
    }

    @Test
    fun `the configuration example is the one shown and it runs`() {
        val database = newDatabase()

        // readme:configuration
        val registry = MigrationRegistry.build { sql("db/migration") }
        val shift =
            Shift.configure(database, registry) {
                historyTable = "my_schema_history"
                appliedBy = "deploy"
                lockTimeout = Duration.ofSeconds(30)
            }
        val result = shift.migrate()
        // readme:end

        assertEquals(listOf("1"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { CustomHistory.exists() })
        assertFalse(transaction(database) { DefaultHistory.exists() })
    }

    @Test
    fun `the baseline example is the one shown and it runs`() {
        val database = newDatabase()
        transaction(database) { SchemaUtils.create(Users) }

        // readme:baseline
        val registry =
            MigrationRegistry.build {
                sql("db/migration")
                kotlin("2", "create items") { SchemaUtils.create(Items) }
            }
        val shift = Shift.configure(database, registry) { baseline("1", "schema created by hand") }
        val result = shift.migrate()
        // readme:end

        assertTrue(result.baselineRecorded)
        assertEquals(listOf("1"), result.ignoredBelowBaseline.map { it.version.toString() })
        assertEquals(listOf("2"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { Items.exists() })
    }

    @Test
    fun `the repair example is the one shown and it runs`() {
        val database = newDatabase()
        val failing = AtomicBoolean(true)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "flaky") { if (failing.get()) error("body failed") }
            }
        assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        failing.set(false)

        // readme:repair
        val shift = Shift.configure(database, registry)
        shift.repair("2")
        val result = shift.migrate()
        // readme:end

        assertEquals(listOf("2"), result.applied.map { it.version.toString() })
    }
}
