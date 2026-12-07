package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals

class SqliteAffinityTest {
    @Test
    fun `the declared type decides the affinity`() {
        val expected =
            mapOf(
                "INT" to SqliteAffinity.INTEGER,
                "BIGINT" to SqliteAffinity.INTEGER,
                "VARCHAR(50)" to SqliteAffinity.TEXT,
                "CLOB" to SqliteAffinity.TEXT,
                "TEXT" to SqliteAffinity.TEXT,
                "BLOB" to SqliteAffinity.BLOB,
                "" to SqliteAffinity.BLOB,
                "DOUBLE" to SqliteAffinity.REAL,
                "FLOAT" to SqliteAffinity.REAL,
                "DECIMAL(10, 2)" to SqliteAffinity.NUMERIC,
                "BOOLEAN" to SqliteAffinity.NUMERIC,
                "FLOATING POINT" to SqliteAffinity.INTEGER,
                "ANY" to SqliteAffinity.ANY,
                " any " to SqliteAffinity.ANY,
            )
        for ((type, affinity) in expected) assertEquals(affinity, SqliteAffinity.of(type), type)
    }
}
