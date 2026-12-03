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
                "a‮b",
                "a​b",
                "﻿a",
            )
        for (description in invalid) {
            val error = assertFailsWith<IllegalArgumentException> { migration(description) }
            val message = error.message.orEmpty()
            assertTrue("1.2" in message, message)
            assertTrue(message.length < 250, "message is ${message.length} chars")
            assertTrue(message.none { it.code < 0x20 || it.code > 0x7E }, message)
        }
    }

    @Test
    fun `accepts ordinary unicode text`() {
        migration("přidat uživatele")
    }
}
