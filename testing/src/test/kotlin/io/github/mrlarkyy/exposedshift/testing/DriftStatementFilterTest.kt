package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriftStatementFilterTest {
    private val filter =
        DriftStatementFilter(
            ignoredColumns = setOf("events" to "date", "users" to "id", "items" to "legacy"),
            foreignKeyNames = setOf("fk_items_user_id__id", "fk_comments_user_id__id"),
        )

    @Test
    fun `a change of an ignored column is noise`() {
        listOf(
            "ALTER TABLE EVENTS ADD DATE DATE NULL",
            "ALTER TABLE events ADD COLUMN \"date\" DATE",
            "alter table public.events drop column date",
            "ALTER TABLE EVENTS ALTER COLUMN DATE SET NOT NULL",
            "ALTER TABLE `events` MODIFY COLUMN `date` DATE",
        ).forEach { assertTrue(filter.isNoise(it), it) }
    }

    @Test
    fun `a quoted table and column with spaces are matched`() {
        val spaced = DriftStatementFilter(setOf("my items" to "my col"), emptySet())
        listOf(
            "ALTER TABLE \"My Items\" ADD COLUMN \"My Col\" INT",
            "ALTER TABLE public.\"My Items\" ALTER COLUMN \"My Col\" SET NOT NULL",
            "ALTER TABLE `My Items` MODIFY COLUMN `My Col` INT",
            "CREATE INDEX \"my idx\" ON \"My Items\" (\"My Col\")",
            "ALTER TABLE \"My Items\" ADD CONSTRAINT \"my uq\" UNIQUE (\"My Col\")",
        ).forEach { assertTrue(spaced.isNoise(it), it) }
        assertFalse(spaced.isNoise("ALTER TABLE \"My Items\" ADD COLUMN \"Other Col\" INT"))
    }

    @Test
    fun `a dot inside a quoted table name is part of the name`() {
        val dotted = DriftStatementFilter(setOf("my.table" to "note"), emptySet())
        listOf(
            "ALTER TABLE \"my.table\" ADD note VARCHAR(50) NOT NULL",
            "ALTER TABLE public.\"my.table\" ADD COLUMN \"note\" INT",
            "ALTER TABLE `my.table` MODIFY COLUMN `note` INT",
            "CREATE INDEX idx ON \"my.table\" (note)",
        ).forEach { assertTrue(dotted.isNoise(it), it) }
        assertFalse(dotted.isNoise("ALTER TABLE my.table ADD note INT"))
    }

    @Test
    fun `a very long quoted name does not overflow the stack`() {
        val long = "a".repeat(10_000)
        val dotted = (1..2_000).joinToString(".") { "p$it" }
        listOf(
            "DROP INDEX \"$long\"",
            "DROP INDEX `$long`",
            "DROP INDEX IF EXISTS public.\"$long\"",
            "DROP INDEX $dotted",
            "ALTER TABLE \"$long\" ADD COLUMN \"x\" INT",
            "CREATE INDEX \"$long\" ON \"t\" (\"c\")",
        ).forEach { assertFalse(filter.isNoise(it), it.take(40)) }
    }

    @Test
    fun `quoted names with doubled quotes and a schema are still read as one name`() {
        val quoted = DriftStatementFilter(setOf("x y" to "c"), emptySet())
        assertTrue(quoted.isNoise("ALTER TABLE \"public\".\"x y\" ADD COLUMN \"c\" INT"))
        val doubled = DriftStatementFilter(setOf("ab\"c" to "c"), emptySet())
        assertTrue(doubled.isNoise("ALTER TABLE \"ab\"\"c\" ADD COLUMN c INT"))
        assertFalse(doubled.isNoise("ALTER TABLE \"ab\"\"c\" ADD COLUMN d INT"))
    }

    @Test
    fun `an ignored column name elsewhere in the statement does not hide it`() {
        listOf(
            "ALTER TABLE EVENTS ADD CREATED DATE NULL",
            "ALTER TABLE EVENTS ADD CREATED DATE DEFAULT 'date'",
            "ALTER TABLE ITEMS ADD CONSTRAINT FK_ITEMS_USER_ID__ID FOREIGN KEY (USER_ID) REFERENCES USERS(ID)",
            "ALTER TABLE ITEMS ADD CONSTRAINT FK_X FOREIGN KEY (LEGACY) REFERENCES OTHERS(ID)",
            "ALTER TABLE USERS ADD EMAIL VARCHAR(100)",
            "ALTER TABLE ITEMS DROP CONSTRAINT users",
        ).forEach { assertFalse(filter.isNoise(it), it) }
    }

    @Test
    fun `an index on an ignored column is noise and another index is not`() {
        assertTrue(filter.isNoise("CREATE INDEX ITEMS_LEGACY ON ITEMS (LEGACY)"))
        assertTrue(filter.isNoise("CREATE UNIQUE INDEX items_multi ON items(title, \"legacy\" DESC)"))
        assertFalse(filter.isNoise("CREATE INDEX ITEMS_TITLE ON ITEMS (TITLE)"))
        assertFalse(filter.isNoise("CREATE INDEX OTHERS_LEGACY ON OTHERS (LEGACY)"))
    }

    @Test
    fun `a unique constraint on an ignored column is noise and another is not`() {
        assertTrue(filter.isNoise("ALTER TABLE ITEMS ADD CONSTRAINT ITEMS_LEGACY_UNIQUE UNIQUE (LEGACY)"))
        assertTrue(filter.isNoise("alter table public.items add constraint \"u\" unique (title, \"legacy\")"))
        assertFalse(filter.isNoise("ALTER TABLE ITEMS ADD CONSTRAINT ITEMS_TITLE_UNIQUE UNIQUE (TITLE)"))
        assertFalse(filter.isNoise("ALTER TABLE OTHERS ADD CONSTRAINT OTHERS_LEGACY_UNIQUE UNIQUE (LEGACY)"))
    }

    @Test
    fun `a foreign key name is matched without quotes and case`() {
        val quoted = DriftStatementFilter(emptySet(), setOf(identifierKey("\"Fk_Quoted\"")))
        assertTrue(quoted.isNoise("DROP INDEX \"FK_QUOTED_INDEX_2\""))
    }

    @Test
    fun `the index of a foreign key is noise whatever its suffix`() {
        listOf(
            "DROP INDEX FK_ITEMS_USER_ID__ID_INDEX_4",
            "DROP INDEX FK_COMMENTS_USER_ID__ID_INDEX_A",
            "DROP INDEX IF EXISTS \"FK_COMMENTS_USER_ID__ID_INDEX_1F\"",
            "DROP INDEX PUBLIC.FK_ITEMS_USER_ID__ID_INDEX_4B_2",
        ).forEach { assertTrue(filter.isNoise(it), it) }
    }

    @Test
    fun `a foreign key index is also noise under the exact constraint name`() {
        assertTrue(filter.isNoise("DROP INDEX FK_ITEMS_USER_ID__ID"))
        assertTrue(filter.isNoise("drop index \"fk_comments_user_id__id\""))
    }

    @Test
    fun `an index of another name is not noise`() {
        listOf(
            "DROP INDEX ITEMS_TITLE",
            "DROP INDEX FK_OTHER_INDEX_4",
            "DROP INDEX FK_ITEMS_USER_ID__ID_INDEX_",
            "DROP INDEX FK_ITEMS_USER_ID__ID_INDEX_XYZ",
            "DROP INDEX MY_FK_ITEMS_USER_ID__ID_INDEX_4",
        ).forEach { assertFalse(filter.isNoise(it), it) }
    }

    @Test
    fun `without ignored columns only foreign key indexes are noise`() {
        val plain = DriftStatementFilter(emptySet(), setOf("fk_a"))
        assertFalse(plain.isNoise("ALTER TABLE EVENTS ADD DATE DATE"))
        assertTrue(plain.isNoise("DROP INDEX FK_A_INDEX_C"))
    }
}
