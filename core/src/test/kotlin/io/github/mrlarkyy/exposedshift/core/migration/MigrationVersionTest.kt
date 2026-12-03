package io.github.mrlarkyy.exposedshift.core.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MigrationVersionTest {
    @Test
    fun `parses the supported forms`() {
        listOf("1", "1.2", "2024.10.01", "20241001120000", "123456789012345678", "0", "0.0.1").forEach {
            assertEquals(it, MigrationVersion.parse(it).toString())
        }
    }

    @Test
    fun `orders numerically independent of input order`() {
        val expected = listOf("1", "1.2", "1.9", "1.10", "2", "2024.10.01")
        val orders =
            listOf(
                listOf("2024.10.01", "1.10", "1", "1.9", "2", "1.2"),
                listOf("1.2", "2", "1.9", "1.10", "2024.10.01", "1"),
                listOf("1.10", "2024.10.01", "2", "1.2", "1", "1.9"),
            )
        for (order in orders) {
            assertEquals(expected, order.map { MigrationVersion.parse(it) }.sorted().map { it.toString() })
        }
    }

    @Test
    fun `trailing zero segments are insignificant`() {
        val one = MigrationVersion.parse("1")
        val oneZero = MigrationVersion.parse("1.0")
        val oneZeroZero = MigrationVersion.parse("1.0.0")
        assertEquals(one, oneZero)
        assertEquals(oneZero, oneZeroZero)
        assertEquals(one.hashCode(), oneZero.hashCode())
        assertEquals(one.hashCode(), oneZeroZero.hashCode())
        assertEquals(0, one.compareTo(oneZeroZero))
        assertEquals(MigrationVersion.parse("1.1"), MigrationVersion.parse("1.01"))
        assertEquals("1.0", oneZero.toString())
        assertNotEquals(MigrationVersion.parse("1.0.1"), one)
        assertTrue(one < MigrationVersion.parse("1.0.1"))
        assertEquals(MigrationVersion.parse("0"), MigrationVersion.parse("0.0"))
    }

    @Test
    fun `rejects invalid versions with a reason`() {
        val cases =
            listOf(
                "" to "length",
                " 1" to "unexpected character",
                "1 " to "unexpected character",
                "1..2" to "empty segment",
                ".1" to "empty segment",
                "1." to "empty segment",
                "-1" to "unexpected character",
                "+1" to "unexpected character",
                "1_2" to "unexpected character",
                "v1" to "unexpected character",
                "1a" to "unexpected character",
                "١" to "unexpected character",
                "１" to "unexpected character",
                "1\u0000" to "unexpected character",
                "1234567890123456789" to "digits",
                Long.MAX_VALUE.toString() to "digits",
                "1".repeat(65) to "length",
            )
        for ((text, reason) in cases) {
            val error = assertFailsWith<IllegalArgumentException>("input ${text.length} chars") { MigrationVersion.parse(text) }
            assertTrue(reason in error.message.orEmpty(), "expected '$reason' in: ${error.message}")
        }
    }

    @Test
    fun `error message for hostile input is bounded and escaped`() {
        val error = assertFailsWith<IllegalArgumentException> { MigrationVersion.parse("x".repeat(10_000)) }
        val message = error.message.orEmpty()
        assertTrue(message.length < 250, "message is ${message.length} chars")
        assertTrue("10000 chars" in message)
        val control = assertFailsWith<IllegalArgumentException> { MigrationVersion.parse("1\n2‮") }
        assertTrue(control.message.orEmpty().none { it.code < 0x20 || it.code > 0x7E })
        assertTrue("\\u202e" in control.message.orEmpty())
    }
}
