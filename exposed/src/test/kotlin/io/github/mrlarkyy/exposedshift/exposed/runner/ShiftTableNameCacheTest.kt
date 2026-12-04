package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.Things
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * SQL migrations run as plain JDBC statements, past Exposed's per-[Database] table name cache, which the runner fills
 * when it finds an existing history table. These tests read table existence without clearing that cache themselves.
 */
class ShiftTableNameCacheTest {
    private object HalfB : Table("half_b")

    /** A database whose history table exists already, as on every run after the first. */
    private fun newH2(): Database {
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        SchemaHistory().ensureCreated(database)
        return database
    }

    @Test
    fun `a table a migration created exists for the same Database after the run`() {
        val database = newH2()

        Shift.configure(database, MigrationRegistry.build { sql("db/shift-run") }).migrate()

        assertTrue(transaction(database) { Things.exists() })
    }

    @Test
    fun `a table a failed migration created before it failed exists for the same Database after the run`() {
        val database = newH2()

        assertFailsWith<MigrationFailedException> {
            Shift.configure(database, MigrationRegistry.build { sql("db/shift-half-ddl") }).migrate()
        }

        assertTrue(transaction(database) { HalfB.exists() })
    }
}
