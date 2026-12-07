package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaDriftQualifiedTest {
    private val tables = DriftSupport.tables

    private fun h2WithSchema(schema: String) =
        DriftSupport.newH2().also { database -> transaction(database) { exec("CREATE SCHEMA $schema") } }

    @Test
    fun `a qualified history table is migrated in its schema and never reported`() {
        val database = h2WithSchema("app")
        val report =
            SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables) {
                historyTable = "app.schema_history"
            }
        report.assertNoDrift()
        val historyTables =
            transaction(database) {
                val found = mutableListOf<String>()
                exec(
                    "SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME LIKE 'SCHEMA_HISTORY%' " +
                        "OR TABLE_NAME LIKE 'schema_history%'",
                ) { rs ->
                    while (rs.next()) found += "${rs.getString(1)}.${rs.getString(2)}".lowercase()
                }
                found
            }
        assertTrue(historyTables.all { it.startsWith("app.") }, historyTables.toString())
        assertTrue(historyTables.isNotEmpty(), historyTables.toString())
    }

    @Test
    fun `comparing again with the same qualified value reports neither the history nor the lock table`() {
        val database = h2WithSchema("app")
        SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables) { historyTable = "app.schema_history" }
        SchemaDrift.compare(database, tables) { historyTable = "app.schema_history" }.assertNoDrift()
    }

    @Test
    fun `a declared table in another schema than the live one is compared there`() {
        val database = h2WithSchema("audit")
        transaction(database) { exec("CREATE TABLE audit.items (id INT PRIMARY KEY)") }
        val report = SchemaDrift.compare(database, listOf(DriftAuditItems))
        assertEquals(emptyList(), report.missingTables, report.toString())
        assertEquals(emptyList(), report.missingColumns, report.toString())
    }

    @Test
    fun `a declared table that exists only in the live schema is named in the failure`() {
        val database = h2WithSchema("audit")
        transaction(database) { exec("CREATE TABLE items (id INT PRIMARY KEY)") }
        val report = SchemaDrift.compare(database, listOf(DriftAuditItems))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("items", ignoreCase = true), report.toString())
    }

    @Test
    fun `check refuses a declared table that already exists in another schema`() {
        val database = h2WithSchema("audit")
        transaction(database) { exec("CREATE TABLE audit.items (id INT PRIMARY KEY)") }
        val error =
            assertFailsWith<IllegalStateException> {
                SchemaDrift.check(database, noopRegistry(), listOf(DriftAuditItems))
            }
        assertTrue(error.message.orEmpty().contains("empty database"), error.message)
    }

    @Test
    fun `check does not refuse a declared table in another schema that is ignored`() {
        val database = h2WithSchema("audit")
        transaction(database) { exec("CREATE TABLE audit.items (id INT PRIMARY KEY)") }
        val report = SchemaDrift.check(database, noopRegistry(), listOf(DriftAuditItems)) { ignoreTables("items") }
        assertEquals(emptyList(), report.missingTables, report.toString())
    }

    @Test
    fun `check does not refuse when the other schema lacks the declared table`() {
        val database = h2WithSchema("audit")
        val report = SchemaDrift.check(database, noopRegistry(), listOf(DriftAuditItems))
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().contains("audit.items", ignoreCase = true), report.toString())
    }

    private fun noopRegistry() = MigrationRegistry.build { kotlin("1", "noop") { } }

    @Test
    fun `an invalid qualified value is refused and not echoed`() {
        val database = DriftSupport.newH2()
        listOf("a.b.c", ".t", "s.", "a;x.b", "A.b", "a.b;secret").forEach { name ->
            val error = assertFailsWith<IllegalArgumentException>(name) { SchemaDrift.compare(database, tables) { historyTable = name } }
            val message = error.message.orEmpty()
            assertFalse(name.isNotEmpty() && message.contains(name), message)
        }
        assertEquals(emptyList(), transaction(database) { SchemaUtils.listTables() })
    }
}
