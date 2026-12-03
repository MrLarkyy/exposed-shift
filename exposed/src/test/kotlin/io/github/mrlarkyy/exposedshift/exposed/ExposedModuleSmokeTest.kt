package io.github.mrlarkyy.exposedshift.exposed

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals

class ExposedModuleSmokeTest {
    @Test
    fun `runs a statement on an in-memory database`() {
        val database = Database.connect("jdbc:h2:mem:smoke;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        val result =
            transaction(database) {
                exec("SELECT 1") { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        assertEquals(1, result)
    }

    @Test
    fun `runs on the expected JDK`() {
        val property = System.getProperty("exposedShift.expectedJdk")
        val expected = checkNotNull(property) { "System property exposedShift.expectedJdk is not set" }
        assertEquals(expected, System.getProperty("java.specification.version"))
    }

    @Test
    fun `runs against the expected Exposed version`() {
        val property = System.getProperty("exposedShift.expectedExposedVersion")
        val expected = checkNotNull(property) { "System property exposedShift.expectedExposedVersion is not set" }
        val location = Table::class.java.protectionDomain.codeSource.location
        val jar = location.path.substringAfterLast('/')
        assertEquals("exposed-core-$expected.jar", jar)
    }
}
