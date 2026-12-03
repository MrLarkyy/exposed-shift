package io.github.mrlarkyy.exposedshift.exposed.lock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LockPollingTest {
    private class FakeClock {
        var now = 0L
        val sleeps = ArrayList<Long>()

        fun sleep(nanos: Long) {
            sleeps.add(nanos)
            now += nanos
        }
    }

    private fun millis(nanos: Long) = nanos / 1_000_000

    @Test
    fun `a zero timeout makes exactly one attempt and does not sleep`() {
        val clock = FakeClock()
        var attempts = 0
        val held = pollUntil(Duration.ZERO, { clock.now }, clock::sleep) { attempts++ >= 0 && false }
        assertFalse(held)
        assertEquals(1, attempts)
        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun `an immediate success makes one attempt`() {
        val clock = FakeClock()
        var attempts = 0
        assertTrue(pollUntil(5.seconds, { clock.now }, clock::sleep) { ++attempts > 0 })
        assertEquals(1, attempts)
        assertTrue(clock.sleeps.isEmpty())
    }

    @Test
    fun `the pause doubles from 10 ms and is capped at 250 ms`() {
        val clock = FakeClock()
        var attempts = 0
        assertTrue(pollUntil(10.seconds, { clock.now }, clock::sleep) { ++attempts == 9 })
        assertEquals(listOf(10L, 20L, 40L, 80L, 160L, 250L, 250L, 250L), clock.sleeps.map(::millis))
    }

    @Test
    fun `the last pause stops at the deadline and one attempt is made there`() {
        val clock = FakeClock()
        var attempts = 0
        val held = pollUntil(25.milliseconds, { clock.now }, clock::sleep) { attempts++ >= 0 && false }
        assertFalse(held)
        assertEquals(listOf(10L, 15L), clock.sleeps.map(::millis))
        assertEquals(3, attempts)
        assertEquals(25L, millis(clock.now))
    }

    @Test
    fun `an interrupt while sleeping goes through`() {
        assertFailsWith<InterruptedException> {
            pollUntil(5.seconds, sleep = { throw InterruptedException() }) { false }
        }
    }
}
