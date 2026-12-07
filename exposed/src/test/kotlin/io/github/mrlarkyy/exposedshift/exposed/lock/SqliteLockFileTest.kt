package io.github.mrlarkyy.exposedshift.exposed.lock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class SqliteLockFileTest {
    @Test
    fun `the default history table keeps the lock file of earlier versions`() {
        assertEquals("/data/app.db-shift.lock", sqliteLockFile("/data/app.db", "schema_history"))
    }

    @Test
    fun `another history table gets a lock file of its own`() {
        assertEquals("/data/app.db-shift-orders_history.lock", sqliteLockFile("/data/app.db", "orders_history"))
    }

    @Test
    fun `a history table of 48 characters fits`() {
        val table = "t".repeat(48)
        assertEquals("/data/app.db-shift-$table.lock", sqliteLockFile("/data/app.db", table))
    }

    @Test
    fun `a lock file name over 255 bytes fails without the path`() {
        val file = "/secret/dir/" + "d".repeat(210) + ".db"
        val error = assertFailsWith<IllegalStateException> { sqliteLockFile(file, "t".repeat(48)) }
        assertFalse("secret" in error.message.orEmpty())
        assertFalse("dddd" in error.message.orEmpty())
        assertEquals("The SQLite migration lock file name is 273 bytes long; the limit is 255", error.message)
    }

    @Test
    fun `the limit counts utf-8 bytes of the file name only`() {
        val longDirectory = "/" + "d".repeat(300) + "/"
        assertEquals(longDirectory + "app.db-shift.lock", sqliteLockFile(longDirectory + "app.db", "schema_history"))
        val wide = "\u00e9".repeat(130)
        assertFailsWith<IllegalStateException> { sqliteLockFile("/data/$wide.db", "schema_history") }
        assertEquals("/data/${"\u00e9".repeat(100)}.db-shift.lock", sqliteLockFile("/data/${"\u00e9".repeat(100)}.db", "schema_history"))
    }

    @Test
    fun `a lock file name of exactly 255 bytes is accepted`() {
        val base = "a".repeat(255 - "-shift.lock".length)
        assertEquals("$base-shift.lock", sqliteLockFile(base, "schema_history"))
        assertFailsWith<IllegalStateException> { sqliteLockFile(base + "a", "schema_history") }
    }

    @Test
    fun `the derivation is deterministic and keeps the directories`() {
        val file = "C:\\data\\sub dir\\app.db"
        assertEquals(sqliteLockFile(file, "orders"), sqliteLockFile(file, "orders"))
        assertEquals("C:\\data\\sub dir\\app.db-shift-orders.lock", sqliteLockFile(file, "orders"))
    }
}
