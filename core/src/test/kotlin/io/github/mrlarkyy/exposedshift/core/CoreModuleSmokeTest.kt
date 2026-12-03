package io.github.mrlarkyy.exposedshift.core

import kotlin.test.Test
import kotlin.test.assertFailsWith

class CoreModuleSmokeTest {
    @Test
    fun `core module does not see Exposed`() {
        assertFailsWith<ClassNotFoundException> {
            Class.forName("org.jetbrains.exposed.v1.core.Table")
        }
    }
}
