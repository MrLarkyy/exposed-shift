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
    fun `the system property wins over CI`() {
        assertEquals(false, DockerGate.required(property = "false", ci = "true"))
        assertEquals(true, DockerGate.required(property = "true", ci = "false"))
    }

    @Test
    fun `falls back to CI when the property is unset`() {
        assertEquals(true, DockerGate.required(property = null, ci = "true"))
        assertEquals(false, DockerGate.required(property = null, ci = null))
    }

    @Test
    fun `probe retries an unavailable answer until it succeeds`() {
        var calls = 0
        assertEquals(true, DockerGate.probe(3, 1) { ++calls == 3 })
        assertEquals(3, calls)
    }

    @Test
    fun `probe gives up after the attempts and does not retry success`() {
        var calls = 0
        assertEquals(false, DockerGate.probe(3, 1) { calls++ < 0 })
        assertEquals(3, calls)
        calls = 0
        assertEquals(true, DockerGate.probe(3, 1) { calls++ >= 0 })
        assertEquals(1, calls)
    }

    @Test
    fun `lets in-process databases through without Docker`() {
        TestDatabase.entries.filterNot { it.needsDocker }.forEach { DockerGate.check(it) }
    }
}
