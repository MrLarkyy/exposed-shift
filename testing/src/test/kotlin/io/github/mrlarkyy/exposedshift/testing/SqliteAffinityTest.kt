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
                "INTEGER" to SqliteAffinity.INTEGER,
                "INTEGER PRIMARY KEY AUTOINCREMENT" to SqliteAffinity.INTEGER,
                "TINYINT" to SqliteAffinity.INTEGER,
                "SMALLINT" to SqliteAffinity.INTEGER,
                "MEDIUMINT" to SqliteAffinity.INTEGER,
                "INT2" to SqliteAffinity.INTEGER,
                "INT8" to SqliteAffinity.INTEGER,
                "UNSIGNED BIG INT" to SqliteAffinity.INTEGER,
                "CHARINT" to SqliteAffinity.INTEGER,
                "NVARCHAR(100)" to SqliteAffinity.TEXT,
                "NCHAR(55)" to SqliteAffinity.TEXT,
                "VARYING CHARACTER(255)" to SqliteAffinity.TEXT,
                "NATIVE CHARACTER(70)" to SqliteAffinity.TEXT,
                "DOUBLE PRECISION" to SqliteAffinity.REAL,
                "REAL" to SqliteAffinity.REAL,
                "SINGLE" to SqliteAffinity.NUMERIC,
                "BINARY(16)" to SqliteAffinity.NUMERIC,
                "NUMERIC" to SqliteAffinity.NUMERIC,
                "DATE" to SqliteAffinity.NUMERIC,
                "DATETIME" to SqliteAffinity.NUMERIC,
            )
        for ((type, affinity) in expected) assertEquals(affinity, SqliteAffinity.of(type), type)
    }
}
