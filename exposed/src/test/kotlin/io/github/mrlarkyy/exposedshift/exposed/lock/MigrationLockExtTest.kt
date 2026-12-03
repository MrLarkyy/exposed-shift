package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationLockException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MigrationLockExtTest {
    private val table = HistoryTableName.of("my_history")

    @Test
    fun `a successful block returns its value and releases once`() {
        val lock = InMemoryMigrationLock()
        val value =
            lock.withLock(1.seconds, "H2", table) {
                assertTrue(lock.isHeld)
                42
            }
        assertEquals(42, value)
        assertEquals(1, lock.acquireCount)
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `a failing block is thrown as it is and the lock is released`() {
        val lock = InMemoryMigrationLock()
        val failure = IllegalStateException("boom")
        val thrown = assertFailsWith<IllegalStateException> { lock.withLock(1.seconds, "H2", table) { throw failure } }
        assertSame(failure, thrown)
        assertEquals(1, lock.releaseCount)
        assertFalse(lock.isHeld)
    }

    @Test
    fun `a release failure is suppressed onto the failure of the block`() {
        val releaseFailure = IllegalArgumentException("release")
        val lock = InMemoryMigrationLock(failOnRelease = releaseFailure)
        val failure = IllegalStateException("boom")
        val thrown = assertFailsWith<IllegalStateException> { lock.withLock(1.seconds, "H2", table) { throw failure } }
        assertSame(failure, thrown)
        assertEquals(listOf<Throwable>(releaseFailure), thrown.suppressed.toList())
    }

    @Test
    fun `a release failure after a successful block is thrown`() {
        val releaseFailure = IllegalArgumentException("release")
        val lock = InMemoryMigrationLock(failOnRelease = releaseFailure)
        val thrown = assertFailsWith<IllegalArgumentException> { lock.withLock(1.seconds, "H2", table) { 1 } }
        assertSame(releaseFailure, thrown)
    }

    @Test
    fun `a timeout names the milliseconds, the dialect and the table but no URL`() {
        val lock = InMemoryMigrationLock()
        assertTrue(lock.acquire(1.seconds))
        val error =
            assertFailsWith<MigrationLockException> {
                lock.withLock(50.milliseconds, "H2", table) { error("must not run") }
            }
        val message = checkNotNull(error.message)
        assertTrue("50 ms" in message, message)
        assertTrue("H2" in message, message)
        assertTrue("my_history" in message, message)
        assertFalse("jdbc:" in message, message)
        assertEquals(Duration.ofMillis(50), error.timeout)
        assertEquals(1, lock.acquireCount)
        assertEquals(0, lock.releaseCount)
    }

    @Test
    fun `an interrupted wait restores the flag and keeps the cause`() {
        val lock = InMemoryMigrationLock()
        assertTrue(lock.acquire(1.seconds))
        val failure = AtomicReference<Throwable>()
        val flag = AtomicReference<Boolean>()
        val waiting = CountDownLatch(1)
        val worker =
            thread {
                waiting.countDown()
                try {
                    lock.withLock(30.seconds, "H2", table) { error("must not run") }
                } catch (thrown: Throwable) {
                    failure.set(thrown)
                    flag.set(Thread.currentThread().isInterrupted)
                }
            }
        waiting.await()
        worker.interrupt()
        worker.join(10_000)
        val thrown = failure.get()
        assertTrue(thrown is MigrationLockException, thrown.toString())
        assertTrue(thrown.cause is InterruptedException)
        assertEquals(true, flag.get())
        assertEquals(1, lock.acquireCount)
        assertEquals(0, lock.releaseCount)
    }
}
