package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistoryTable
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.Collections
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Two runners, each with its own [Database] object, on one database: Exposed's table name cache is per object. The
 * first object fills its cache through Exposed directly, before the second one creates the history table, so the code
 * under test meets a stale cache.
 */
class ShiftRepairStaleCacheTest {
    private val registry = MigrationRegistry.build { kotlin("1", "first") {} }

    private fun connect(
        name: String,
        config: DatabaseConfig? = null,
    ): Database = Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver", databaseConfig = config)

    /** Fills the table name cache of [database] while the history table is missing. */
    private fun cacheMissingHistoryTable(database: Database) {
        assertFalse(transaction(database) { SchemaHistoryTable(HistoryTableName.DEFAULT).exists() })
    }

    @Test
    fun `repair finds a history table another runner created after this one looked`() {
        val name = UUID.randomUUID().toString()
        val first = connect(name)
        val second = connect(name)
        cacheMissingHistoryTable(first)

        val schemaHistory = SchemaHistory()
        schemaHistory.ensureCreated(second)
        transaction(second) {
            schemaHistory.append(entry(1))
            schemaHistory.append(entry(2, success = false))
        }

        Shift.configure(first, registry).repair("2")

        assertEquals(listOf(1), history(second).map { it.installedRank })
        assertFalse(history(first).any { !it.success })
    }

    @Test
    fun `ensureCreated does not try to create a table another runner created after this one looked`() {
        val name = UUID.randomUUID().toString()
        val statements = Collections.synchronizedList(ArrayList<String>())
        val logger =
            object : SqlLogger {
                override fun log(
                    context: StatementContext,
                    transaction: Transaction,
                ) {
                    statements.add(context.sql(transaction))
                }
            }
        val first = connect(name, DatabaseConfig { sqlLogger = logger })
        val second = connect(name)
        cacheMissingHistoryTable(first)

        val schemaHistory = SchemaHistory()
        schemaHistory.ensureCreated(second)
        schemaHistory.ensureCreated(first)

        assertFalse(statements.any { it.trimStart().startsWith("CREATE TABLE", ignoreCase = true) }, statements.toString())
        assertTrue(transaction(first) { SchemaHistoryTable(HistoryTableName.DEFAULT).exists() })
    }
}
