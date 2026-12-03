package io.github.mrlarkyy.exposedshift.core.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigrationSetTest {
    private fun migration(
        version: String,
        description: String = "m$version",
        kind: MigrationKind = MigrationKind.SQL,
    ): Migration = Migration(MigrationVersion.parse(version), description, kind, MigrationChecksum.ofText(description))

    private fun versions(set: MigrationSet) = set.migrations.map { it.version.toString() }

    @Test
    fun `orders by version independent of input order`() {
        val all = listOf("2024.10.01", "1.10", "1", "1.9", "2", "1.2").map { migration(it) }
        val expected = listOf("1", "1.2", "1.9", "1.10", "2", "2024.10.01")
        assertEquals(expected, versions(MigrationSet.of(all)))
        assertEquals(expected, versions(MigrationSet.of(all.reversed())))
        assertEquals(MigrationSet.of(all), MigrationSet.of(all.reversed()))
    }

    @Test
    fun `list is unmodifiable and detached from the input`() {
        val source = mutableListOf(migration("2"), migration("1"))
        val set = MigrationSet.of(source)
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (set.migrations as MutableList<Migration>).add(migration("3")) }
        source.add(migration("3"))
        source.clear()
        assertEquals(listOf("1", "2"), versions(set))
    }

    @Test
    fun `rejects duplicate versions naming the version once and staying bounded`() {
        val description = "\u00E9\uD83D\uDE00".repeat(60)
        val first = migration("1.2", "first one", MigrationKind.SQL)
        val second = migration("1.2", "second one", MigrationKind.KOTLIN)
        val message = assertFailsWith<IllegalArgumentException> { MigrationSet.of(listOf(first, second)) }.message.orEmpty()
        assertEquals(1, Regex("1\\.2").findAll(message).count(), message)
        assertTrue(message.length <= 120, "message is ${message.length} chars")
        val long = "9".repeat(18) + "." + "9".repeat(18) + "." + "9".repeat(18)
        val hostile = migration(long, description.take(200), MigrationKind.KOTLIN)
        val other = migration(long, description.take(100), MigrationKind.SQL)
        val bounded = assertFailsWith<IllegalArgumentException> { MigrationSet.of(listOf(hostile, other)) }.message.orEmpty()
        assertTrue(bounded.length <= 120, "message is ${bounded.length} chars")
        assertTrue(bounded.none { it.code < 0x20 || it.code > 0x7E }, bounded)
    }

    @Test
    fun `rejects versions written differently but equal`() {
        assertFailsWith<IllegalArgumentException> { MigrationSet.of(listOf(migration("1"), migration("1.0"))) }
        assertFailsWith<IllegalArgumentException> { MigrationSet.of(listOf(migration("1.1"), migration("2"), migration("1.01"))) }
    }

    @Test
    fun `accepts empty input and gaps`() {
        assertEquals(emptyList(), MigrationSet.of(emptyList()).migrations)
        assertEquals(listOf("1", "5", "2024.10.01"), versions(MigrationSet.of(listOf("2024.10.01", "1", "5").map { migration(it) })))
    }
}
