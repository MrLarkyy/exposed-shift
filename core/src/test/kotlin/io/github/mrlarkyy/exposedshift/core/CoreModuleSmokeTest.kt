package io.github.mrlarkyy.exposedshift.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoreModuleSmokeTest {
    @Test
    fun `runs on the expected JDK`() {
        val property = System.getProperty("exposedShift.expectedJdk")
        val expected = checkNotNull(property) { "System property exposedShift.expectedJdk is not set" }
        assertEquals(expected, System.getProperty("java.specification.version"))
    }

    @Test
    fun `core module does not see Exposed`() {
        assertFailsWith<ClassNotFoundException> {
            Class.forName("org.jetbrains.exposed.v1.core.Table")
        }
    }
}
