package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun reportOf(
    missingTables: List<String> = emptyList(),
    missingColumns: List<String> = emptyList(),
    unexpectedTables: List<String> = emptyList(),
    unexpectedColumns: List<String> = emptyList(),
    statements: List<String> = emptyList(),
    changedDefaults: List<String> = emptyList(),
) = SchemaDriftReport(
    missingTables = missingTables,
    missingColumns = missingColumns,
    unexpectedTables = unexpectedTables,
    unexpectedColumns = unexpectedColumns,
    statements = statements,
    changedDefaults = changedDefaults,
)

class SchemaDriftReportTest {
    @Test
    fun `an empty report is clean and does not fail`() {
        val report = reportOf()
        assertTrue(report.isClean)
        assertEquals("No schema drift", report.toString())
        report.assertNoDrift()
    }

    @Test
    fun `every section is rendered and named`() {
        val report =
            reportOf(
                missingTables = listOf("orders"),
                missingColumns = listOf("items.qty"),
                unexpectedTables = listOf("leftover"),
                unexpectedColumns = listOf("items.note"),
                statements = listOf("ALTER TABLE items ADD qty INT"),
            )
        assertFalse(report.isClean)
        val text = report.toString()
        listOf(
            "Missing tables (1):",
            "\"orders\"",
            "Missing columns (1):",
            "\"items.qty\"",
            "Unexpected tables (1):",
            "\"leftover\"",
            "Unexpected columns (1):",
            "\"items.note\"",
            "Statements the migrations lack (1):",
            "\"ALTER TABLE items ADD qty INT\"",
        ).forEach { assertTrue(text.contains(it), "Missing $it in:\n$text") }
    }

    @Test
    fun `a section shows at most 50 lines and counts the rest`() {
        val report = reportOf(missingTables = (1..120).map { "t%03d".format(it) })
        val text = report.toString()
        assertTrue(text.contains("Missing tables (120):"))
        assertTrue(text.contains("\"t050\""))
        assertFalse(text.contains("\"t051\""))
        assertTrue(text.contains("... and 70 more"))
    }

    @Test
    fun `control characters in names are escaped`() {
        val text = reportOf(unexpectedTables = listOf("a\nb\u0007c")).toString()
        assertTrue(text.contains("\"a\\u000ab\\u0007c\""), text)
        assertFalse(text.contains('\u0007'))
        assertEquals(2, text.lines().size - 1)
    }

    @Test
    fun `a long statement keeps its quotes and is only cut far out`() {
        val statement = "CREATE TABLE \"items\" (" + "col INT, ".repeat(40) + "id INT)"
        assertTrue(statement.length > 300)
        val text = reportOf(statements = listOf(statement)).toString()
        assertTrue(text.contains("\"$statement\""), text)
        val huge = "x".repeat(5000)
        val cut = reportOf(statements = listOf(huge)).toString()
        assertTrue(cut.contains("...(5000 chars)"), cut)
    }

    @Test
    fun `control characters in a statement are escaped`() {
        val text = reportOf(statements = listOf("ALTER TABLE a\nADD b\u0007 INT ")).toString()
        assertTrue(text.contains("\"ALTER TABLE a\\u000aADD b\\u0007 INT\\u2028\""), text)
        assertEquals(2, text.lines().size - 1)
    }

    @Test
    fun `changed defaults alone make the report unclean and are rendered as given`() {
        val line = "\"items.qty\": database \"1\", tables \"0\""
        val report = reportOf(changedDefaults = listOf(line))
        assertFalse(report.isClean)
        assertEquals("Schema drift detected\nChanged column defaults (1):\n  - $line", report.toString())
    }

    @Test
    fun `changed defaults show at most 50 lines`() {
        val text = reportOf(changedDefaults = (1..60).map { "line%03d".format(it) }).toString()
        assertTrue(text.contains("Changed column defaults (60):"))
        assertTrue(text.contains("line050"))
        assertFalse(text.contains("line051"))
        assertTrue(text.contains("... and 10 more"))
    }

    @Test
    fun `assertNoDrift throws an AssertionError carrying the report`() {
        val report = reportOf(missingTables = listOf("orders"))
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertEquals(report.toString(), error.message)
    }

    @Test
    fun `lists are sorted and without duplicates whatever the input order`() {
        val first = reportOf(missingTables = listOf("b", "a", "b"))
        val second = reportOf(missingTables = listOf("a", "b"))
        assertEquals(listOf("a", "b"), first.missingTables)
        assertEquals(second.toString(), first.toString())
    }
}
