package io.github.mrlarkyy.exposedshift.core.history

import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HistoryEntryTest {
    private val migration = Migration(MigrationVersion.parse("1"), "create users", MigrationKind.SQL, MigrationChecksum.ofText("x"))

    private fun entry(
        rank: Int = 1,
        appliedBy: String = "deploy",
        appliedAt: Instant = Instant.parse("2024-05-01T10:15:30.123Z"),
        time: Long = 5,
        success: Boolean = true,
    ) = HistoryEntry(rank, migration, appliedBy, appliedAt, time, success)

    @Test
    fun `accepts a valid entry`() {
        val entry = entry()
        assertEquals(1, entry.installedRank)
        assertEquals("deploy", entry.appliedBy)
        assertEquals(5, entry.executionTimeMillis)
        assertTrue(entry.success)
    }

    @Test
    fun `rejects ranks below 1`() {
        assertFailsWith<IllegalArgumentException> { entry(rank = 0) }
        assertFailsWith<IllegalArgumentException> { entry(rank = -1) }
    }

    @Test
    fun `rejects a negative execution time`() {
        assertFailsWith<IllegalArgumentException> { entry(time = -1) }
    }

    @Test
    fun `rejects invalid applied-by text`() {
        val invalid =
            listOf(
                "",
                " ",
                "a".repeat(101),
                "a\nb",
                "a" + Char(0x202E) + "b",
                "a" + Char(0xD800),
            )
        for (text in invalid) {
            val e = assertFailsWith<IllegalArgumentException> { entry(appliedBy = text) }
            assertTrue(e.message.orEmpty().startsWith("Invalid history entry at rank 1: "), e.message)
        }
        entry(appliedBy = "a".repeat(100))
    }

    @Test
    fun `truncates the instant to milliseconds`() {
        val entry = entry(appliedAt = Instant.parse("2024-05-01T10:15:30.123456789Z"))
        assertEquals(Instant.parse("2024-05-01T10:15:30.123Z"), entry.appliedAt)
    }

    @Test
    fun `rejects instants outside epoch to year 9999`() {
        assertFailsWith<IllegalArgumentException> { entry(appliedAt = Instant.EPOCH.minusMillis(1)) }
        assertFailsWith<IllegalArgumentException> { entry(appliedAt = Instant.parse("9999-12-31T23:59:59.999Z").plusMillis(1)) }
        entry(appliedAt = Instant.EPOCH)
        entry(appliedAt = Instant.parse("9999-12-31T23:59:59.999Z"))
    }

    @Test
    fun `equals and hashCode follow all values`() {
        assertEquals(entry(), entry())
        assertEquals(entry().hashCode(), entry().hashCode())
        assertNotEquals(entry(), entry(rank = 2))
        assertNotEquals(entry(), entry(success = false))
        assertNotEquals(entry(), entry(appliedBy = "other"))
        assertNotEquals(entry(), entry(time = 6))
    }

    @Test
    fun `toString escapes untrusted text`() {
        val text = entry(appliedBy = "a" + Char(0xE9) + "b").toString()
        assertTrue(text.contains("\\u00e9"), text)
        assertTrue(text.none { it.code > 0x7E }, text)
    }

    @Test
    fun `error messages stay short for worst-case input`() {
        val e = assertFailsWith<IllegalArgumentException> { entry(appliedBy = Char(1).toString().repeat(500)) }
        assertTrue(e.message.orEmpty().length < 160, e.message)
        val blank = assertFailsWith<IllegalArgumentException> { entry(appliedBy = "a".repeat(5000)) }
        assertTrue(blank.message.orEmpty().length < 160, blank.message)
    }
}
