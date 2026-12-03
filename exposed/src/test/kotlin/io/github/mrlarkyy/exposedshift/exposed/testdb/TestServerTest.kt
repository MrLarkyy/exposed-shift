package io.github.mrlarkyy.exposedshift.exposed.testdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TestServerTest {
    private val properties =
        mapOf(
            "exposedShift.image.postgresql.oldest" to "15",
            "exposedShift.image.postgresql.newest" to "19",
            "exposedShift.image.mysql.oldest" to "8.4",
            "exposedShift.image.mysql.newest" to "9.7",
            "exposedShift.image.mariadb.oldest" to "10.11",
            "exposedShift.image.mariadb.newest" to "12.3",
        )

    @Test
    fun `resolves the image of each server from its property`() {
        val servers = TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB)
        assertEquals(
            listOf("postgres:15-alpine", "postgres:19-alpine", "mysql:8.4", "mysql:9.7", "mariadb:10.11", "mariadb:12.3"),
            servers.map { it.imageFrom(properties::get) },
        )
    }

    @Test
    fun `lists oldest before newest for each kind in the given order`() {
        assertEquals(
            listOf(
                TestServer(TestDatabase.MARIADB, ServerVersion.OLDEST),
                TestServer(TestDatabase.MARIADB, ServerVersion.NEWEST),
                TestServer(TestDatabase.POSTGRESQL, ServerVersion.OLDEST),
                TestServer(TestDatabase.POSTGRESQL, ServerVersion.NEWEST),
            ),
            TestServer.all(TestDatabase.MARIADB, TestDatabase.POSTGRESQL),
        )
    }

    @Test
    fun `names the property when it is missing or blank`() {
        val server = TestServer(TestDatabase.MYSQL, ServerVersion.OLDEST)
        val missing = assertFailsWith<IllegalStateException> { server.imageFrom { null } }
        assertTrue("exposedShift.image.mysql.oldest" in missing.message.orEmpty())
        assertFailsWith<IllegalStateException> { server.tagFrom { " " } }
    }

    @Test
    fun `refuses a database that is not a server`() {
        assertFailsWith<IllegalArgumentException> { TestServer(TestDatabase.H2, ServerVersion.NEWEST) }
    }

    @Test
    fun `receives the tags the build passes`() {
        TestServer.all(TestDatabase.POSTGRESQL, TestDatabase.MYSQL, TestDatabase.MARIADB).forEach {
            assertTrue(it.tag.isNotBlank(), "$it has a tag")
        }
    }
}
