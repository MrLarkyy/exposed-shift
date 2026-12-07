package io.github.mrlarkyy.exposedshift.exposed.dialect

import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

@Tag("benchmark")
class MysqlStatementSplitterBenchmarkTest {
    private val budget = 500.milliseconds
    private val mebibyte = 1024 * 1024

    @Test
    fun `splits a 1 MiB delimiter script of about 25000 pieces within budget`() {
        val piece = "INSERT INTO t VALUES (1, 'some text');//\n"
        val script = "DELIMITER //\n" + piece.repeat((mebibyte - 13) / piece.length)
        var statements = 0
        val elapsed = measureTime { statements = MysqlStatementSplitter.split(script)?.size ?: 0 }
        assertTrue(statements >= 24_000, "split into $statements statements")
        assertTrue(elapsed < budget, "took $elapsed")
    }

    @Test
    fun `splits 50000 short pieces of a delimiter script within budget`() {
        val script = "DELIMITER //\n" + "select 1//\n".repeat(50_000)
        var statements = 0
        val elapsed = measureTime { statements = MysqlStatementSplitter.split(script)?.size ?: 0 }
        assertEquals(50_000, statements)
        assertTrue(elapsed < budget, "took $elapsed")
    }

    @Test
    fun `refuses a 1 MiB unterminated string within budget`() {
        val script = "DELIMITER //\nselect '" + "x".repeat(mebibyte)
        val elapsed = measureTime { assertFailsWith<ScriptSyntaxException> { MysqlStatementSplitter.split(script) } }
        assertTrue(elapsed < budget, "took $elapsed")
    }
}
