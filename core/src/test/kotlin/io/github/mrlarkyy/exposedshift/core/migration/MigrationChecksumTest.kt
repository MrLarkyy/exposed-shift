package io.github.mrlarkyy.exposedshift.core.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MigrationChecksumTest {
    // Expected values are the published SHA-256 vectors for "" and "abc", and sha256sum output for the others.
    private val empty = "v1:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private val abc = "v1:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val sql = "v1:3be8fd1598f96a77d4b13b8a016c3232d85e39a50d922ef61c5b3be164c7f5c4"
    private val eAcute = "v1:4a99557e4033c3539de2eb65472017cad5f9557f7a0625a09f1c3f6e2ba69c4c"
    private val eDecomposed = "v1:bf12767b0f2a56b2190075bae8169f656e3ce8d6357d4aff184bc6c7ea48f9f6"

    private fun sum(text: String) = MigrationChecksum.ofText(text).toString()

    @Test
    fun `matches the published vectors`() {
        assertEquals(empty, sum(""))
        assertEquals(abc, sum("abc"))
    }

    @Test
    fun `line endings, bom and trailing whitespace do not change the value`() {
        listOf("abc\n", "abc\r\n", "abc\r", "\uFEFFabc", "abc  \t\r\n\r\n", "abc \n\n\n", "abc\n \t").forEach {
            assertEquals(abc, sum(it), "input ${it.length} chars")
        }
        assertEquals(empty, sum("\n\r\n \t\n"))
        assertEquals(empty, sum("\uFEFF"))
    }

    @Test
    fun `multi-line vector is stable across line endings`() {
        listOf(
            "CREATE TABLE t (id INT);\nINSERT INTO t VALUES (1);",
            "CREATE TABLE t (id INT);\r\nINSERT INTO t VALUES (1);",
            "CREATE TABLE t (id INT);\rINSERT INTO t VALUES (1);",
            "CREATE TABLE t (id INT);\r\nINSERT INTO t VALUES (1);\n",
            "CREATE TABLE t (id INT);  \t\rINSERT INTO t VALUES (1);\r\n\r\n",
            "\uFEFFCREATE TABLE t (id INT); \nINSERT INTO t VALUES (1); ",
        ).forEach { assertEquals(sql, sum(it)) }
    }

    @Test
    fun `content changes change the value`() {
        assertNotEquals(abc, sum("a bc"))
        assertNotEquals(abc, sum(" abc"))
        assertNotEquals(sum("a\nb"), sum("a\n\nb"))
        assertNotEquals(sum("a b"), sum("a  b"))
        assertNotEquals(abc, sum("ABC"))
    }

    @Test
    fun `non-ascii text is hashed as utf-8 without normalisation`() {
        assertEquals(eAcute, sum("\u00E9"))
        assertEquals(eDecomposed, sum("e\u0301"))
        assertNotEquals(sum("\u00E9"), sum("e\u0301"))
    }

    @Test
    fun `rejects unpaired surrogates`() {
        assertFailsWith<IllegalArgumentException> { MigrationChecksum.ofText("\uD800") }
        assertFailsWith<IllegalArgumentException> { MigrationChecksum.ofText("a\uDC00b") }
        assertEquals(sum("\uD83D\uDE00"), sum("\uD83D\uDE00\n"))
    }

    @Test
    fun `parse round-trips the text form`() {
        val checksum = MigrationChecksum.ofText("abc")
        assertEquals(checksum, MigrationChecksum.parse(checksum.toString()))
        assertEquals(checksum.hashCode(), MigrationChecksum.parse(abc).hashCode())
        assertEquals(abc, MigrationChecksum.parse(abc).toString())
    }

    @Test
    fun `parse rejects anything but v1 and 64 lowercase hex digits`() {
        val hex = abc.removePrefix("v1:")
        val invalid =
            listOf(
                abc.uppercase(),
                "v1:" + hex.uppercase(),
                "v1:" + hex.dropLast(1),
                "v1:" + hex + "0",
                "v2:$hex",
                hex,
                "",
                "v1:",
                "v1:" + "g" + hex.drop(1),
                "x".repeat(10_000),
                "v1:" + "a".repeat(10_000),
                "\u202E".repeat(10_000),
                "v1:" + "\u202E".repeat(10_000),
                "v1:" + "\uD83D\uDE00".repeat(32),
                "v1:" + "\u00E9".repeat(64),
            )
        for (text in invalid) {
            val message = assertFailsWith<IllegalArgumentException> { MigrationChecksum.parse(text) }.message.orEmpty()
            assertTrue(message.length <= 120, "message is ${message.length} chars: $message")
            assertTrue(message.none { it.code < 0x20 || it.code > 0x7E }, message)
        }
    }
}
