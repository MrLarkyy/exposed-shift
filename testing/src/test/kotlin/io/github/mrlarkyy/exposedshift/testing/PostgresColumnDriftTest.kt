package io.github.mrlarkyy.exposedshift.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PostgresColumnDriftTest {
    private val ignored = setOf("items" to "price", "items" to "qty", "items" to "id", "items" to "title")

    private fun strip(statement: String): String? = PostgresColumnDrift.withoutIgnoredTypes(statement, ignored)

    @Test
    fun `a type only statement disappears`() {
        assertNull(strip("ALTER TABLE items ALTER COLUMN title TYPE VARCHAR(80)"))
    }

    @Test
    fun `the type part with a comma is cut and the rest kept`() {
        assertEquals(
            "ALTER TABLE items ALTER COLUMN price SET NOT NULL",
            strip("ALTER TABLE items ALTER COLUMN price TYPE DECIMAL(10, 2), ALTER COLUMN price SET NOT NULL"),
        )
    }

    @Test
    fun `the 1_0 shape keeps the default`() {
        assertEquals(
            "ALTER TABLE items ALTER COLUMN qty SET DEFAULT 0",
            strip("ALTER TABLE items ALTER COLUMN qty TYPE INT, ALTER COLUMN qty SET DEFAULT 0"),
        )
    }

    @Test
    fun `an auto increment fix keeps the dropped default`() {
        assertEquals(
            "ALTER TABLE items ALTER COLUMN id DROP DEFAULT",
            strip("ALTER TABLE items ALTER COLUMN id TYPE BIGINT, ALTER COLUMN id DROP DEFAULT"),
        )
    }

    @Test
    fun `a column that is not ignored stays unchanged`() {
        val statement = "ALTER TABLE items ALTER COLUMN body TYPE TEXT, ALTER COLUMN body SET NOT NULL"
        assertEquals(statement, strip(statement))
    }

    @Test
    fun `quoted and schema qualified names match case insensitively`() {
        assertEquals(
            "ALTER TABLE public.\"Items\" ALTER COLUMN \"Title\" SET NOT NULL",
            strip("ALTER TABLE public.\"Items\" ALTER COLUMN \"Title\" TYPE VARCHAR(80), ALTER COLUMN \"Title\" SET NOT NULL"),
        )
    }

    @Test
    fun `quoted names with spaces match`() {
        val spaced = setOf("my items" to "my title")
        assertEquals(
            "ALTER TABLE \"My Items\" ALTER COLUMN \"My Title\" SET NOT NULL",
            PostgresColumnDrift.withoutIgnoredTypes(
                "ALTER TABLE \"My Items\" ALTER COLUMN \"My Title\" TYPE TEXT, ALTER COLUMN \"My Title\" SET NOT NULL",
                spaced,
            ),
        )
        assertNull(
            PostgresColumnDrift.withoutIgnoredTypes(
                "ALTER TABLE \"My Items\" ALTER COLUMN \"My Title\" TYPE TEXT",
                spaced,
            ),
        )
    }

    @Test
    fun `other statements stay unchanged`() {
        val statements =
            listOf(
                "ALTER TABLE items ALTER COLUMN qty SET DEFAULT nextval('items_qty_seq')",
                "ALTER SEQUENCE items_qty_seq OWNED BY items.qty",
                "CREATE INDEX items_price ON items (price)",
            )
        for (statement in statements) assertEquals(statement, strip(statement))
    }

    @Test
    fun `an empty set keeps every statement`() {
        val statement = "ALTER TABLE items ALTER COLUMN price TYPE DECIMAL(10, 2)"
        assertEquals(statement, PostgresColumnDrift.withoutIgnoredTypes(statement, emptySet()))
    }
}
