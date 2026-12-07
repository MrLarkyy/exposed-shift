package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException
import java.sql.Statement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class JdbcMigrationDialectTest {
    private val sent = ArrayList<String>()

    private fun connection(failOn: String? = null): Connection {
        val statement =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Statement::class.java)) { _, method, args ->
                when (method.name) {
                    "execute" -> {
                        val sql = args[0] as String
                        sent.add(sql)
                        if (failOn != null && failOn in sql) throw SQLException("boom")
                        false
                    }

                    "close" -> {
                        Unit
                    }

                    else -> {
                        throw UnsupportedOperationException(method.name)
                    }
                }
            }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Connection::class.java)) { _, method, _ ->
            if (method.name == "createStatement") statement else throw UnsupportedOperationException(method.name)
        } as Connection
    }

    private fun dialect(splitter: ((String) -> List<ScriptStatement>?)?) =
        JdbcMigrationDialect(
            "Test",
            transactionalDdl = false,
            lockFactory = MigrationLockFactory { _, _ -> throw UnsupportedOperationException() },
            splitter = splitter,
        )

    @Test
    fun `without a splitter the script is one statement`() {
        dialect(null).executeOn(connection(), "SELECT 1; SELECT 2;")
        assertEquals(listOf("SELECT 1; SELECT 2;"), sent)
    }

    @Test
    fun `with a splitter the statements run one by one in order`() {
        dialect(MysqlStatementSplitter::split).executeOn(connection(), "SELECT 1;\nSELECT 2;")
        assertEquals(listOf("SELECT 1", "SELECT 2"), sent)
    }

    @Test
    fun `a script the splitter refuses to split goes as one text`() {
        val script = "CREATE PROCEDURE p() BEGIN SELECT 1; END;"
        dialect(MysqlStatementSplitter::split).executeOn(connection(), script)
        assertEquals(listOf(script), sent)
    }

    @Test
    fun `the failing statement is named and the statements after it do not run`() {
        val script = "SELECT 1;\n\nSELECT broken;\nSELECT 3;"
        val error =
            assertFailsWith<SQLException> { dialect(MysqlStatementSplitter::split).executeOn(connection(failOn = "broken"), script) }
        assertEquals(listOf("SELECT 1", "SELECT broken"), sent)
        val marker = assertIs<FailingStatement>(error.suppressed.single())
        assertEquals(script.indexOf("SELECT broken"), marker.offset)
    }

    @Test
    fun `a failing piece after a delimiter command carries its absolute offset`() {
        val script = "SELECT 1;\nDELIMITER //\nCREATE PROCEDURE p() BEGIN SELECT 1; END//\n\nSELECT broken//\nDELIMITER ;\nSELECT 3;"
        val error =
            assertFailsWith<SQLException> { dialect(MysqlStatementSplitter::split).executeOn(connection(failOn = "broken"), script) }
        assertEquals(listOf("SELECT 1", "CREATE PROCEDURE p() BEGIN SELECT 1; END", "SELECT broken"), sent)
        val marker = assertIs<FailingStatement>(error.suppressed.single())
        assertEquals(script.indexOf("SELECT broken"), marker.offset)
        assertEquals(5, ScriptLines.lineOf(script, marker.offset))
    }

    @Test
    fun `a dialect without a splitter ignores the delimiter command`() {
        val script = "DELIMITER\n\nSELECT 1;"
        dialect(null).checkScript(script)
        dialect(null).executeOn(connection(), script)
        assertEquals(listOf(script), sent)
    }

    @Test
    fun `a script the splitter refuses is refused before anything is sent`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                dialect(MysqlStatementSplitter::split).checkScript("SELECT 1;\n\nDELIMITER\nSELECT 1;;")
            }
        assertEquals(emptyList(), sent)
        assertEquals(3, assertIs<ScriptSyntaxException>(error).line)
        dialect(MysqlStatementSplitter::split).checkScript("DELIMITER ;;\nSELECT 1;;")
        dialect(MysqlStatementSplitter::split).checkScript("SELECT 1; SELECT 2;")
        dialect(null).checkScript("DELIMITER ;;")
    }
}
