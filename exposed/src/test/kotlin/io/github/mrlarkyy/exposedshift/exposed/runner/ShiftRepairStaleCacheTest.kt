package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Two runners, each with its own [Database] object, on one database: Exposed's table name cache is per object. */
class ShiftRepairStaleCacheTest {
    private val registry = MigrationRegistry.build { kotlin("1", "first") {} }

    private fun connect(name: String): Database = Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    @Test
    fun `repair finds a history table another runner created after this one looked`() {
        val name = UUID.randomUUID().toString()
        val first = connect(name)
        val second = connect(name)
        val shift = Shift.configure(first, registry)

        assertFailsWith<IllegalArgumentException> { shift.repair("2") }

        val schemaHistory = SchemaHistory()
        schemaHistory.ensureCreated(second)
        transaction(second) {
            schemaHistory.append(entry(1))
            schemaHistory.append(entry(2, success = false))
        }
        assertTrue(transaction(first) { schemaHistory.exists() })

        shift.repair("2")

        assertEquals(listOf(1), history(second).map { it.installedRank })
        assertFalse(history(first).any { !it.success })
    }

    @Test
    fun `ensureCreated does not try to create a table another runner created after this one looked`() {
        val name = UUID.randomUUID().toString()
        val first = connect(name)
        val second = connect(name)
        val schemaHistory = SchemaHistory()
        assertFalse(transaction(first) { schemaHistory.exists() })

        schemaHistory.ensureCreated(second)
        schemaHistory.ensureCreated(first)

        assertTrue(transaction(first) { schemaHistory.exists() })
    }
}
