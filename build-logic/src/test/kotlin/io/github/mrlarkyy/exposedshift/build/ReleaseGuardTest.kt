package io.github.mrlarkyy.exposedshift.build

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseGuardTest {
    @Test
    fun `a snapshot may be published unsigned`() {
        assertNull(ReleaseGuard.problem("0.1.0-SNAPSHOT", signed = false))
    }

    @Test
    fun `a release without a signing key is refused with a message naming only the variable and the version`() {
        assertEquals(
            "release version 1.2.3 needs the SIGNING_KEY environment variable",
            ReleaseGuard.problem("1.2.3", signed = false),
        )
    }

    @Test
    fun `a signed release may be published`() {
        assertNull(ReleaseGuard.problem("1.2.3", signed = true))
    }

    @Test
    fun `a blank signing value counts as absent`() {
        assertNull(ReleaseGuard.signingValue(null))
        assertNull(ReleaseGuard.signingValue(""))
        assertNull(ReleaseGuard.signingValue("  \n"))
        assertEquals("ABCDEF12", ReleaseGuard.signingValue("ABCDEF12"))
    }
}
