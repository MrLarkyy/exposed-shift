package io.github.mrlarkyy.exposedshift.core.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MigrationTest {
    private val version = MigrationVersion.parse("1.2")
    private val checksum = MigrationChecksum.ofText("select 1;")

    private fun migration(description: String) = Migration(version, description, MigrationKind.SQL, checksum)

    @Test
    fun `constructs a valid migration`() {
        val migration = migration("add users")
        assertEquals(version, migration.version)
        assertEquals("add users", migration.description)
        assertEquals(MigrationKind.SQL, migration.kind)
        assertEquals(checksum, migration.checksum)
        assertEquals(200, migration("d".repeat(200)).description.length)
    }

    @Test
    fun `equality covers all four fields`() {
        val base = migration("add users")
        assertEquals(base, migration("add users"))
        assertEquals(base.hashCode(), migration("add users").hashCode())
        assertNotEquals(base, migration("add accounts"))
        assertNotEquals(base, Migration(MigrationVersion.parse("1.3"), "add users", MigrationKind.SQL, checksum))
        assertNotEquals(base, Migration(version, "add users", MigrationKind.KOTLIN, checksum))
        assertNotEquals(base, Migration(version, "add users", MigrationKind.SQL, MigrationChecksum.ofText("select 2;")))
    }

    @Test
    fun `rejects invalid descriptions naming the version`() {
        val invalid =
            listOf(
                "",
                "   ",
                "d".repeat(201),
                "a\nb",
                "a\tb",
                "a\u0000",
                "a\u202Eb",
                "a\u200Bb",
                "\uFEFFa",
                "a\u2028b",
                "a\u2029b",
                "a\uD800",
                "\uDC00a",
                "a\uD83Db",
                "a\uDE00\uD83D",
                "a\uDB40\uDC41b",
                "a\uDB40\uDC01b",
                "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F",
            )
        for (description in invalid) {
            val error = assertFailsWith<IllegalArgumentException> { migration(description) }
            val message = error.message.orEmpty()
            assertTrue("1.2" in message, message)
            assertTrue(message.length <= 120, "message is ${message.length} chars")
            assertTrue(message.none { it.code < 0x20 || it.code > 0x7E }, message)
        }
    }

    @Test
    fun `accepts valid surrogate pairs`() {
        migration("add \uD83D\uDE00 emoji")
    }

    @Test
    fun `error messages stay bounded for hostile non-ascii versions and descriptions`() {
        val hostile = listOf("\u202E".repeat(10_000), "\uD83D\uDE00".repeat(5_000), "\u00E9".repeat(201))
        for (description in hostile) {
            val message = assertFailsWith<IllegalArgumentException> { migration(description) }.message.orEmpty()
            assertTrue(message.length <= 120, "message is ${message.length} chars")
        }
    }

    @Test
    fun `worst case message with a maximum length version stays bounded`() {
        val longVersion = MigrationVersion.parse("1.".repeat(32).dropLast(1) + "1")
        val descriptions =
            listOf("d".repeat(199) + "\u202E", "d".repeat(199) + "\uD800", "d".repeat(201), " ".repeat(200))
        for (description in descriptions) {
            val message =
                assertFailsWith<IllegalArgumentException> {
                    Migration(longVersion, description, MigrationKind.SQL, checksum)
                }.message.orEmpty()
            assertTrue(message.length <= 120, "message is ${message.length} chars: $message")
        }
    }

    @Test
    fun `accepts ordinary unicode text`() {
        migration("p\u0159idat u\u017Eivatele")
    }
}
