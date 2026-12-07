package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ColumnDriftTest {
    @Test
    fun `SQLite gets the comparison`() {
        assertSame(SqliteColumnDrift, ColumnDrift.forDialect(SQLiteDialect()))
    }

    @Test
    fun `PostgreSQL gets the type part removal`() {
        assertSame(PostgresColumnDrift, ColumnDrift.forDialect(PostgreSQLDialect()))
    }

    @Test
    fun `H2, MySQL and MariaDB keep every statement`() {
        val statement = "ALTER TABLE items MODIFY COLUMN title VARCHAR(80) NOT NULL"
        for (dialect in listOf(H2Dialect(), MysqlDialect(), MariaDBDialect())) {
            val strategy = ColumnDrift.forDialect(dialect)
            assertEquals(statement, strategy.withoutIgnoredTypes(statement, setOf("items" to "title")), dialect::class.simpleName)
        }
    }

    @Test
    fun `other dialects report nothing`() {
        for (dialect in listOf(H2Dialect(), PostgreSQLDialect())) {
            val strategy = ColumnDrift.forDialect(dialect)
            assertTrue(strategy !== SqliteColumnDrift, dialect::class.simpleName)
            val changes = strategy.changes(listOf(DriftItems), emptySet(), emptySet())
            assertEquals(emptyList(), changes.defaults)
            assertEquals(emptyList(), changes.types)
            assertEquals(emptyList(), changes.nullability)
        }
    }

    @Test
    fun `a type line names both type texts and affinities`() {
        val line = SqliteColumnDrift.changedTypeLine("items.qty", "TEXT", "INT")
        assertEquals("\"items.qty\": database \"TEXT\" (TEXT affinity), tables \"INT\" (INTEGER affinity)", line)
    }

    @Test
    fun `a type line escapes and cuts a hostile live type`() {
        val line = SqliteColumnDrift.changedTypeLine("t.c", "a\"\n\u0007" + "x".repeat(1000), "INT")
        assertTrue(line.startsWith("\"t.c\": database \"a\\u0022\\u000a\\u0007"), line)
        assertTrue(line.contains("...(1004 chars)"), line)
        assertTrue(line.endsWith("tables \"INT\" (INTEGER affinity)"), line)
        assertEquals(1, line.lines().size, line)
    }

    @Test
    fun `a nullability line names both directions`() {
        assertEquals("\"t.c\": database NULL, tables NOT NULL", SqliteColumnDrift.changedNullabilityLine("t.c", false, true))
        assertEquals("\"t.c\": database NOT NULL, tables NULL", SqliteColumnDrift.changedNullabilityLine("t.c", true, false))
    }

    @Test
    fun `a report line escapes and cuts both sides`() {
        val line = SqliteColumnDrift.changedDefaultLine("t.c", "a\"\n" + "x".repeat(1000), null)
        assertTrue(line.startsWith("\"t.c\": database \"a\\u0022"), line)
        assertTrue(line.contains("...(1003 chars)"), line)
        assertTrue(line.endsWith("tables none"), line)
        assertTrue(line.lines().size == 1, line)
    }
}
