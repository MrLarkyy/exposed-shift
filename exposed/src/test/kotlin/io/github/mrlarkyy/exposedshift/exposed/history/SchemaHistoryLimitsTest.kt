package io.github.mrlarkyy.exposedshift.exposed.history

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SchemaHistoryLimitsTest {
    @Test
    fun `maxRows must be positive and leave room for the two extra rows`() {
        assertFailsWith<IllegalArgumentException> { SchemaHistory(maxRows = 0) }
        assertFailsWith<IllegalArgumentException> { SchemaHistory(maxRows = -1) }
        assertFailsWith<IllegalArgumentException> { SchemaHistory(maxRows = Int.MAX_VALUE) }
        assertFailsWith<IllegalArgumentException> { SchemaHistory(maxRows = Int.MAX_VALUE - 1) }
        SchemaHistory(maxRows = 1)
        SchemaHistory(maxRows = Int.MAX_VALUE - 2)
    }

    @Test
    fun `every kind name fits the kind column`() {
        for (kind in MigrationKind.entries) {
            assertTrue(kind.name.length <= SchemaHistoryTable.KIND_LENGTH, kind.name)
        }
        assertTrue(SchemaHistoryLayout.MARKER_KIND.length <= SchemaHistoryTable.KIND_LENGTH)
    }

    @Test
    fun `maximum-length values round-trip for every kind`() {
        val database = newDatabase()
        val history = SchemaHistory()
        history.ensureCreated(database)
        assertTrue(MigrationKind.entries.size < 10)
        val entries =
            MigrationKind.entries.mapIndexed { index, kind ->
                val version = "11" + ".1".repeat(30) + ".$index"
                assertEquals(SchemaHistoryTable.VERSION_LENGTH, version.length)
                HistoryEntry(
                    installedRank = index + 1,
                    migration =
                        Migration(
                            MigrationVersion.parse(version),
                            "d".repeat(SchemaHistoryTable.DESCRIPTION_LENGTH),
                            kind,
                            MigrationChecksum.ofText("sql $index"),
                        ),
                    appliedBy = "a".repeat(SchemaHistoryTable.APPLIED_BY_LENGTH),
                    appliedAt = Instant.ofEpochMilli(1_700_000_000_000L + index),
                    executionTimeMillis = Long.MAX_VALUE - index,
                    success = true,
                )
            }
        transaction(database) { entries.forEach(history::append) }
        assertEquals(entries, transaction(database) { history.readAll() })
    }
}
