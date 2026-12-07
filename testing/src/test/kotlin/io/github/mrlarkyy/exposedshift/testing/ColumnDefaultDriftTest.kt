package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ColumnDefaultDriftTest {
    @Test
    fun `SQLite gets the comparison`() {
        assertSame(SqliteColumnDefaultDrift, ColumnDefaultDrift.forDialect(SQLiteDialect()))
    }

    @Test
    fun `other dialects report nothing`() {
        for (dialect in listOf(H2Dialect(), PostgreSQLDialect())) {
            val strategy = ColumnDefaultDrift.forDialect(dialect)
            assertTrue(strategy !== SqliteColumnDefaultDrift, dialect::class.simpleName)
            assertEquals(emptyList(), strategy.changedDefaults(listOf(DriftItems), emptySet()))
        }
    }

    @Test
    fun `a report line escapes and cuts both sides`() {
        val line = SqliteColumnDefaultDrift.changedDefaultLine("t.c", "a\"\n" + "x".repeat(1000), null)
        assertTrue(line.startsWith("\"t.c\": database \"a\\u0022"), line)
        assertTrue(line.contains("...(1003 chars)"), line)
        assertTrue(line.endsWith("tables none"), line)
        assertTrue(line.lines().size == 1, line)
    }
}
