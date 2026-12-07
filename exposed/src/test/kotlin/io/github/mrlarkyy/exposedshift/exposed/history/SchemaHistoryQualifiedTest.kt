package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.entry
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SchemaHistoryQualifiedTest {
    private fun tablesIn(
        database: Database,
        schema: String,
    ): List<String> =
        transaction(database) {
            val names = mutableListOf<String>()
            exec("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = '$schema'") { rs ->
                while (rs.next()) names += rs.getString(1)
            }
            names
        }

    @Test
    fun `a qualified table is created and used in its schema`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE SCHEMA app") }
        val history = SchemaHistory(HistoryTableName.of("app.schema_history"))
        history.ensureCreated(database)
        transaction(database) { history.append(entry(1)) }
        assertEquals(listOf(entry(1)), transaction(database) { history.readAll() })
        assertEquals(listOf("schema_history"), tablesIn(database, "APP").map { it.lowercase() })
        assertFalse(tablesIn(database, "PUBLIC").any { it.equals("schema_history", ignoreCase = true) })
        assertEquals(listOf(entry(1)), transaction(database) { history.readIfReady("public") })
    }

    @Test
    fun `a missing schema fails with the table and the schema but without the driver message`() {
        val database = newDatabase()
        val history = SchemaHistory(HistoryTableName.of("nowhere.schema_history"))
        val e = assertFailsWith<IllegalStateException> { history.ensureCreated(database) }
        val message = assertNotNull(e.message)
        assertTrue(message.contains("nowhere.schema_history"), message)
        assertTrue(message.contains("schema nowhere"), message)
        assertTrue(message.contains("H2"), message)
        assertFalse(message.contains("jdbc:"), message)
        assertNotNull(e.cause)
    }
}
