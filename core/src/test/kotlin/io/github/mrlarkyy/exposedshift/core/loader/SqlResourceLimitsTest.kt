package io.github.mrlarkyy.exposedshift.core.loader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class SqlResourceLimitsTest {
    @Test
    fun `defaults are pinned`() {
        val limits = SqlResourceLimits.DEFAULT
        assertEquals(1024 * 1024, limits.maxFileBytes)
        assertEquals(10_000, limits.maxFiles)
        assertEquals(255, limits.maxFileNameLength)
        assertEquals(64L * 1024 * 1024, limits.maxTotalBytes)
        assertEquals(SqlResourceLimits(), limits)
    }

    @Test
    fun `rejects non-positive values`() {
        assertFailsWith<IllegalArgumentException> { SqlResourceLimits(maxFileBytes = 0) }
        assertFailsWith<IllegalArgumentException> { SqlResourceLimits(maxFileBytes = Int.MAX_VALUE) }
        assertFailsWith<IllegalArgumentException> { SqlResourceLimits(maxFiles = 0) }
        assertFailsWith<IllegalArgumentException> { SqlResourceLimits(maxFileNameLength = -1) }
        assertFailsWith<IllegalArgumentException> { SqlResourceLimits(maxTotalBytes = 0) }
    }

    @Test
    fun `equals and hashCode follow the values`() {
        val a = SqlResourceLimits(maxFiles = 5)
        assertEquals(a, SqlResourceLimits(maxFiles = 5))
        assertEquals(a.hashCode(), SqlResourceLimits(maxFiles = 5).hashCode())
        assertNotEquals(a, SqlResourceLimits(maxFiles = 6))
        assertEquals(
            "SqlResourceLimits(maxFileBytes=1048576, maxFiles=5, maxFileNameLength=255, maxTotalBytes=67108864)",
            a.toString(),
        )
    }
}
