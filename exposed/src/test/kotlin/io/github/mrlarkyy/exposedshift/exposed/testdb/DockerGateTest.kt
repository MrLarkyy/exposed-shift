package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.testdb.DockerGate.Decision
import kotlin.test.Test
import kotlin.test.assertEquals

class DockerGateTest {
    @Test
    fun `runs when Docker is available whether or not it is required`() {
        assertEquals(Decision.RUN, DockerGate.decide(available = true, required = false))
        assertEquals(Decision.RUN, DockerGate.decide(available = true, required = true))
    }

    @Test
    fun `skips when Docker is unavailable and not required`() {
        assertEquals(Decision.SKIP, DockerGate.decide(available = false, required = false))
    }

    @Test
    fun `fails when Docker is unavailable and required`() {
        assertEquals(Decision.FAIL, DockerGate.decide(available = false, required = true))
    }

    @Test
    fun `lets in-process databases through without Docker`() {
        TestDatabase.entries.filterNot { it.needsDocker }.forEach { DockerGate.check(it) }
    }
}
