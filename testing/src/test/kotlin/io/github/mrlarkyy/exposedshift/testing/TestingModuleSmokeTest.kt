package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import kotlin.test.Test
import kotlin.test.assertEquals

class TestingModuleSmokeTest {
    @Test
    fun `runs on the expected JDK`() {
        val property = System.getProperty("exposedShift.expectedJdk")
        val expected = checkNotNull(property) { "System property exposedShift.expectedJdk is not set" }
        assertEquals(expected, System.getProperty("java.specification.version"))
    }

    @Test
    fun `sees the expected Exposed version through the exposed module`() {
        val property = System.getProperty("exposedShift.expectedExposedVersion")
        val expected = checkNotNull(property) { "System property exposedShift.expectedExposedVersion is not set" }
        val location = Table::class.java.protectionDomain.codeSource.location
        val jar = location.path.substringAfterLast('/')
        assertEquals("exposed-core-$expected.jar", jar)
    }
}
