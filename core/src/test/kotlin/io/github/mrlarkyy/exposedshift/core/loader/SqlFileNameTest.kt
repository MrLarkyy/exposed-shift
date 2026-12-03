package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqlFileNameTest {
    private val location = ClasspathLocation.parse("db/migration")
    private val limits = SqlResourceLimits.DEFAULT

    private fun parse(name: String) = SqlFileName.parse(location, name, limits)

    private fun assertRejected(
        name: String,
        vararg fragments: String,
    ) {
        val error = assertFailsWith<IllegalArgumentException> { parse(name) }
        val message = error.message.orEmpty()
        assertTrue("db/migration/" in message, message)
        for (fragment in fragments) assertTrue(fragment in message, "'$fragment' not in: $message")
    }

    @Test
    fun `parses a simple name`() {
        val parsed = assertNotNull(parse("V1__init.sql"))
        assertEquals(MigrationVersion.parse("1"), parsed.version)
        assertEquals("init", parsed.description)
        assertEquals("db/migration/V1__init.sql", parsed.resource)
    }

    @Test
    fun `parses a dotted version and turns underscores into spaces`() {
        val parsed = assertNotNull(parse("V2024.10.01__add_users.sql"))
        assertEquals(MigrationVersion.parse("2024.10.01"), parsed.version)
        assertEquals("add users", parsed.description)
    }

    @Test
    fun `splits at the first double underscore`() {
        val parsed = assertNotNull(parse("V2__a__b.sql"))
        assertEquals(MigrationVersion.parse("2"), parsed.version)
        assertEquals("a  b", parsed.description)
    }

    @Test
    fun `ignores other extensions`() {
        assertNull(parse("README.md"))
        assertNull(parse("V1__init.sql.bak"))
        assertNull(parse("notes"))
    }

    @Test
    fun `rejects a lowercase v`() {
        assertRejected("v1__x.sql", "uppercase V")
    }

    @Test
    fun `rejects a missing separator`() {
        assertRejected("V1.sql", "V<version>__<description>.sql")
    }

    @Test
    fun `rejects an empty description`() {
        assertRejected("V1__.sql", "description is empty")
    }

    @Test
    fun `rejects an empty version`() {
        assertRejected("V__x.sql", "V<version>__<description>.sql")
    }

    @Test
    fun `rejects an underscore inside the version`() {
        assertRejected("V1_1__x.sql", "Invalid version")
    }

    @Test
    fun `rejects an uppercase extension`() {
        assertRejected("V1__x.SQL", "lowercase")
    }

    @Test
    fun `rejects a name longer than the limit`() {
        val name = "V1__" + "a".repeat(252) + ".sql"
        assertEquals(260, name.length)
        assertRejected(name, "260 characters", "at most 255")
    }

    @Test
    fun `rejects an invisible bidirectional override in the description`() {
        val error = assertFailsWith<IllegalArgumentException> { parse("V1__a" + 0x202E.toChar() + "b.sql") }
        val message = error.message.orEmpty()
        assertTrue("db/migration/V1__a" in message, message)
        assertTrue("\\u202e" in message, message)
        assertTrue(message.all { it.code in 0x20..0x7E }, message)
    }

    @Test
    fun `accepts the longest description and rejects a name over a custom limit`() {
        val name = "V1__" + "a".repeat(200) + ".sql"
        assertNotNull(parse(name))
        val strict = SqlResourceLimits(maxFileNameLength = 10)
        val error = assertFailsWith<IllegalArgumentException> { SqlFileName.parse(location, "V1__abcdefg.sql", strict) }
        assertTrue("at most 10" in error.message.orEmpty(), error.message)
    }
}
