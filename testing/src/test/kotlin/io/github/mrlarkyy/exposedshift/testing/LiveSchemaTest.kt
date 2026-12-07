package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveSchemaTest {
    private val live: Map<Table, List<String>> = mapOf(DriftUnderscore to listOf("id", "note"))

    @Test
    fun `a drop of a column the table does not have is spurious`() {
        assertTrue(LiveSchema.dropsAbsentColumn("ALTER TABLE a_b DROP COLUMN extra", live))
        assertTrue(LiveSchema.dropsAbsentColumn("alter table A_B drop column EXTRA;", live))
    }

    @Test
    fun `a drop of a live column is kept`() {
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE a_b DROP COLUMN note", live))
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE A_B DROP COLUMN NOTE", live))
    }

    @Test
    fun `a drop on a table of another schema of the same name is kept`() {
        val ledger: Map<Table, List<String>> = mapOf(DriftLedgerItems to listOf("id", "note"))
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE entries DROP COLUMN extra", ledger))
        assertTrue(LiveSchema.dropsAbsentColumn("ALTER TABLE ledger.entries DROP COLUMN extra", ledger))
    }

    @Test
    fun `a quoted table or column is matched like the unquoted form`() {
        assertTrue(LiveSchema.dropsAbsentColumn("ALTER TABLE \"a_b\" DROP COLUMN extra", live))
        assertTrue(LiveSchema.dropsAbsentColumn("ALTER TABLE a_b DROP COLUMN \"extra\";", live))
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE \"a_b\" DROP COLUMN \"note\"", live))
    }

    @Test
    fun `a dot inside a quoted table name is part of the name`() {
        val dotted: Map<Table, List<String>> = mapOf(DriftDottedName to listOf("id", "note"))
        assertTrue(LiveSchema.dropsAbsentColumn("ALTER TABLE \"my.table\" DROP COLUMN extra", dotted))
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE my.table DROP COLUMN extra", dotted))
        assertFalse(LiveSchema.dropsAbsentColumn("ALTER TABLE \"my.table\" DROP COLUMN note", dotted))
    }

    @Test
    fun `an other or unknown-table statement is kept`() {
        listOf(
            "ALTER TABLE a_b ADD extra INT",
            "ALTER TABLE other DROP COLUMN extra",
        ).forEach { assertFalse(LiveSchema.dropsAbsentColumn(it, live), it) }
    }
}
