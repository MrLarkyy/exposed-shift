package io.github.mrlarkyy.exposedshift.testing

import java.sql.Connection
import java.sql.DriverManager
import java.sql.Statement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** Checks the conversion rules the default comparison assumes against a real in-memory SQLite. */
class SqliteConversionTest {
    private fun <T> withConnection(block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite::memory:").use(block)

    private fun firstString(
        statement: Statement,
        sql: String,
    ): String =
        statement.executeQuery(sql).use { rows ->
            rows.next()
            rows.getString(1)
        }

    private fun storedInTextColumn(literal: String): String =
        withConnection { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("CREATE TABLE t (c TEXT DEFAULT $literal)")
                statement.executeUpdate("INSERT INTO t DEFAULT VALUES")
                firstString(statement, "SELECT c FROM t")
            }
        }

    private fun typeInIntegerColumn(text: String): String =
        withConnection { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("CREATE TABLE t (c INT)")
                statement.executeUpdate("INSERT INTO t VALUES ('${text.replace("'", "''")}')")
                firstString(statement, "SELECT typeof(c) FROM t")
            }
        }

    @Test
    fun `a text column stores the number as SQLite renders it`() {
        val literals = listOf("1.50", "0x10", "+1", "1e2", "007", "-0x10", "0.5", "123.456", "0.1", "2.5e3", "1.0")
        for (literal in literals) {
            val number = SqliteDefaultText.canonical(literal) as SqliteDefault.Number
            assertEquals(storedInTextColumn(literal), number.sqliteText, literal)
        }
    }

    @Test
    fun `a numeric column converts only plain decimal text`() {
        for (text in listOf("16", " 16 ", "-1", "+1.5e1", "1.", ".5")) {
            assertNotNull(SqliteDefaultText.numberOrNull(text), text)
            assertNotEquals("text", typeInIntegerColumn(text), text)
        }
        for (text in listOf("0x10", "- 1", "1_0", "abc", "")) {
            assertEquals(null, SqliteDefaultText.numberOrNull(text), text)
            assertEquals("text", typeInIntegerColumn(text), text)
        }
    }
}
