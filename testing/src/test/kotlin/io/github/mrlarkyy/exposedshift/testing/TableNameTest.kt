package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals

class TableNameTest {
    @Test
    fun `a dot inside quotes is part of the name`() {
        assertEquals(TableName(null, "my.table"), TableName.parse("\"my.table\""))
        assertEquals(TableName(null, "my.table"), TableName.parse("`my.table`"))
    }

    @Test
    fun `a dot between parts separates the schema`() {
        assertEquals(TableName("s", "t"), TableName.parse("s.t"))
        assertEquals(TableName("s", "t"), TableName.parse("\"s\".\"t\""))
        assertEquals(TableName("s", "a.b"), TableName.parse("s.\"a.b\""))
        assertEquals(TableName(null, "plain"), TableName.parse("plain"))
    }

    @Test
    fun `a doubled quote is one quote of the name`() {
        assertEquals(TableName(null, "a\"b.c"), TableName.parse("\"a\"\"b.c\""))
    }

    @Test
    fun `a text that is not a run of name parts is split at its last dot`() {
        assertEquals(TableName("my table", "x"), TableName.parse("my table.x"))
        assertEquals(TableName(null, "ab"), TableName.parse("\"ab"))
    }

    @Test
    fun `a listed name loses the current scope or any schema before its last dot`() {
        assertEquals("my.table", TableName.listedKey("PUBLIC.my.table", "PUBLIC"))
        assertEquals("my.table", TableName.listedKey("public.my.table", "PUBLIC"))
        assertEquals("table", TableName.listedKey("ledger.table", "PUBLIC"))
        assertEquals("entries", TableName.listedKey("Entries", "public"))
    }

    @Test
    fun `without a scope a listed name stays whole`() {
        assertEquals("my.table", TableName.listedKey("my.table", ""))
    }
}
