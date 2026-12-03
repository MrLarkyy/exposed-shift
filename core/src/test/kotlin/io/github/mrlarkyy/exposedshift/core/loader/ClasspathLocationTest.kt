package io.github.mrlarkyy.exposedshift.core.loader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ClasspathLocationTest {
    @Test
    fun `accepts a location with and without a trailing slash`() {
        assertEquals("db/migration", ClasspathLocation.parse("db/migration").value)
        assertEquals("db/migration", ClasspathLocation.parse("db/migration/").value)
        assertEquals("a.b_c-d/E1", ClasspathLocation.parse("a.b_c-d/E1").value)
    }

    @Test
    fun `builds resource paths`() {
        assertEquals("db/migration/V1__x.sql", ClasspathLocation.parse("db/migration/").resourcePath("V1__x.sql"))
    }

    @Test
    fun `rejects invalid locations`() {
        val invalid =
            listOf("", "/", "/db", "db//m", "db/../x", "./db", "db/.", "..", "db\\m", "classpath:db", "db:m", "db m", "a".repeat(256))
        for (text in invalid) {
            val error = assertFailsWith<IllegalArgumentException>("'$text'") { ClasspathLocation.parse(text) }
            assertTrue(error.message.orEmpty().startsWith("Invalid classpath location"), error.message)
        }
    }

    @Test
    fun `hints at the classpath prefix`() {
        val error = assertFailsWith<IllegalArgumentException> { ClasspathLocation.parse("classpath:db") }
        assertTrue("without the \"classpath:\" prefix" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `accepts a location of exactly 255 characters`() {
        assertEquals(255, ClasspathLocation.parse("a".repeat(255)).value.length)
    }
}
