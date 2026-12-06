package io.github.mrlarkyy.exposedshift.exposed.runner

import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SqlFailureLineTest {
    private val script =
        """
        -- creates things; with a comment
        CREATE TABLE a (id INT);

        /* block ; comment */
        INSERT INTO a VALUES (1), (2);
        INSERT INTO a VALUES ('x;
        y');
        CREATE FUNCTION f() RETURNS int AS ${'$'}${'$'} BEGIN RETURN 1; END; ${'$'}${'$'} LANGUAGE plpgsql;
        BROKEN STATEMENT
        """.trimIndent()

    @Test
    fun `statement starts skip comments and ignore a semicolon in quotes and dollar quoting`() {
        val lines = SqlFailureLine.statementStarts(script).map { offset -> script.substring(0, offset).count { it == '\n' } + 1 }
        assertEquals(listOf(2, 5, 6, 8, 9), lines)
    }

    @Test
    fun `a PostgreSQL position maps to the line where its statement starts`() {
        val offset = script.indexOf("y');") + 1
        assertEquals(6, SqlFailureLine.find(script, SQLException("ERROR: boom\n  Position: ${offset + 1}")))
    }

    @Test
    fun `a MySQL line maps to the statement that holds it`() {
        assertEquals(6, SqlFailureLine.find(script, SQLException("You have an error near 'y' at line 7")))
        assertEquals(9, SqlFailureLine.find(script, SQLException("You have an error near 'x' at line 9")))
    }

    @Test
    fun `an H2 statement text is located in the script`() {
        val failure = SQLException("Table \"X\" not found; SQL statement:\nBROKEN STATEMENT [42102-232]")
        assertEquals(9, SqlFailureLine.find(script, failure))
    }

    @Test
    fun `the cause chain and the next exceptions are searched`() {
        val inner = SQLException("inner")
        inner.setNextException(SQLException("ERROR: x\n  Position: 1"))
        assertEquals(2, SqlFailureLine.find(script, RuntimeException("wrapper", inner)))
    }

    @Test
    fun `a failure without a position gives no line`() {
        assertNull(SqlFailureLine.find(script, SQLException("no such table: missing")))
        assertNull(SqlFailureLine.find("", SQLException("Position: 3")))
    }
}
