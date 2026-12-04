package io.github.mrlarkyy.exposedshift.exposed.dialect

import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class EmbeddedDriverVersionTest {
    @Test
    fun `H2 driver is the version of the running lane`() {
        val expected = expectedVersion("exposedShift.expectedH2Version")
        assertEquals(expected, driverVersion("jdbc:h2:mem:driver_version_h2"), "H2 driver version on the classpath")
    }

    @Test
    fun `sqlite-jdbc driver is the version of the running lane`() {
        val expected = expectedVersion("exposedShift.expectedSqliteJdbcVersion")
        assertEquals(expected, driverVersion("jdbc:sqlite::memory:"), "sqlite-jdbc driver version on the classpath")
    }

    private fun expectedVersion(property: String): String =
        checkNotNull(System.getProperty(property)) { "System property $property is not set" }

    private fun driverVersion(url: String): String =
        DriverManager.getConnection(url).use { connection ->
            connection.metaData.driverVersion.substringBefore(' ')
        }
}
