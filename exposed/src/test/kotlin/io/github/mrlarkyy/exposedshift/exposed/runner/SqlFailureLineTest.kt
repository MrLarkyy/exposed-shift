package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.dialect.FailingStatement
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
    fun `a PostgreSQL position inside the failing statement is checked against the name the server quotes`() {
        val failure = SQLException("ERROR: syntax error at or near \"BROKEN\"\n  Position: 1")
        assertEquals(9, SqlFailureLine.find(script, failure))
        val elsewhere = SQLException("ERROR: syntax error at or near \"BROKEN\"\n  Position: 4")
        assertNull(SqlFailureLine.find(script, elsewhere))
    }

    @Test
    fun `a PostgreSQL position in the whole script is found when the quoted name stands there`() {
        val offset = script.indexOf("BROKEN")
        val failure = SQLException("ERROR: syntax error at or near \"BROKEN\"\n  Position: ${offset + 1}")
        assertEquals(9, SqlFailureLine.find(script, failure))
    }

    @Test
    fun `a PostgreSQL position of a script of one statement needs no quoted name`() {
        assertEquals(2, SqlFailureLine.find("\nSELECT 1,;", SQLException("ERROR: x\n  Position: 10")))
    }

    @Test
    fun `a PostgreSQL position is found whatever language the driver prints its label in`() {
        val failure = SQLException("ERROR: syntax error at or near \"BROKEN\"\n  Pozice: 1")
        assertEquals(9, SqlFailureLine.find(script, failure))
    }

    @Test
    fun `a PostgreSQL position without a quoted name in a longer script gives no line`() {
        assertNull(SqlFailureLine.find(script, SQLException("ERROR: boom\n  Position: 3")))
    }

    @Test
    fun `a MySQL line of a one-statement script is the line of the script`() {
        val single = "CREATE TABLE a (id INT)\n\nINSERT INTO a VALUES (1),;"
        assertEquals(1, SqlFailureLine.find(single, SQLException("You have an error near ';' at line 3")))
    }

    @Test
    fun `a MySQL statement of a longer script is found by the text the server quotes or not at all`() {
        assertEquals(9, SqlFailureLine.find(script, SQLException("You have an error near 'BROKEN STATEMENT' at line 1")))
        assertNull(SqlFailureLine.find(script, SQLException("You have an error near ');' at line 1")))
        assertNull(SqlFailureLine.find(script, SQLException("You have an error near 'not in the script' at line 1")))
    }

    @Test
    fun `an H2 statement text is located in the script`() {
        val failure = SQLException("Table \"X\" not found; SQL statement:\nBROKEN STATEMENT [42102-232]")
        assertEquals(9, SqlFailureLine.find(script, failure))
    }

    @Test
    fun `a failing statement named by the dialect gives the exact line without reading the message`() {
        val failure = SQLException("no position here")
        failure.addSuppressed(FailingStatement(script.indexOf("BROKEN")))
        assertEquals(9, SqlFailureLine.find(script, RuntimeException("wrapper", failure)))
        val outside = SQLException("x")
        outside.addSuppressed(FailingStatement(script.length + 5))
        assertNull(SqlFailureLine.find(script, outside))
    }

    @Test
    fun `a failing statement counts CRLF and a lone CR as one line break each`() {
        for ((script, line) in listOf("A;\r\nB;\r\nBROKEN" to 3, "A;\rB;\rBROKEN" to 3, "A;\n\rBROKEN" to 3, "A;\r\n\r\nBROKEN" to 3)) {
            val failure = SQLException("no position here")
            failure.addSuppressed(FailingStatement(script.indexOf("BROKEN")))
            assertEquals(line, SqlFailureLine.find(script, failure), script)
        }
    }

    @Test
    fun `a MySQL near message of a script with a malformed DELIMITER command gives no line`() {
        assertNull(SqlFailureLine.find("DELIMITER\nSELECT 1;", SQLException("You have an error near 'x' at line 1")))
    }

    @Test
    fun `the cause chain and the next exceptions are searched`() {
        val inner = SQLException("inner")
        inner.setNextException(SQLException("ERROR: x\n  Position: 1"))
        assertEquals(1, SqlFailureLine.find("SELECT 1,;", RuntimeException("wrapper", inner)))
    }

    @Test
    fun `a failure without a position gives no line`() {
        assertNull(SqlFailureLine.find(script, SQLException("no such table: missing")))
        assertNull(SqlFailureLine.find("", SQLException("ERROR: x\n  Position: 3")))
    }

    @Test
    fun `a PostgreSQL position that reads as a position in two statements gives no line`() {
        val two = "UPDATE a SET x = name;\nUPDATE b SET x = name;"
        assertNull(SqlFailureLine.find(two, SQLException("ERROR: column \"name\" does not exist\n  Position: 18")))
    }

    @Test
    fun `an H2 statement text that occurs twice gives no line`() {
        val twice = "INSERT INTO a VALUES (1);\nINSERT INTO a VALUES (1);"
        val failure = SQLException("Unique index violation; SQL statement:\nINSERT INTO a VALUES (1) [23505-232]")
        assertNull(SqlFailureLine.find(twice, failure))
    }

    @Test
    fun `a MySQL line is trusted for a script with a hash comment holding an apostrophe`() {
        val commented = "# don't panic\nSELECT 1,;"
        assertEquals(2, SqlFailureLine.find(commented, SQLException("You have an error near ';' at line 2")))
    }
}
