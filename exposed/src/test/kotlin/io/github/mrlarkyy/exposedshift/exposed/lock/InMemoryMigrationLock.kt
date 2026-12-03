package io.github.mrlarkyy.exposedshift.exposed.lock

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import org.jetbrains.exposed.v1.jdbc.Database
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/**
 * A fake lock for tests: one in-process permit. Several runners that share one instance exclude each other, as a
 * real database lock would.
 *
 * @property onAcquired runs right after each successful acquire, before the caller proceeds.
 * @property failOnRelease when set, [release] gives the permit back and then throws it.
 * @property lost when set, [ensureHeld] reports the lock as lost.
 */
internal class InMemoryMigrationLock(
    @Volatile var onAcquired: () -> Unit = {},
    @Volatile var failOnRelease: Throwable? = null,
    @Volatile var lost: Boolean = false,
) : MigrationLock {
    private val permit = Semaphore(1)
    private val acquired = AtomicInteger()
    private val released = AtomicInteger()

    val acquireCount: Int get() = acquired.get()
    val releaseCount: Int get() = released.get()
    val isHeld: Boolean get() = permit.availablePermits() == 0

    val factory: MigrationLockFactory =
        MigrationLockFactory { _: Database, _: HistoryTableName -> this }

    override fun acquire(timeout: Duration): Boolean {
        if (!permit.tryAcquire(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) return false
        acquired.incrementAndGet()
        try {
            onAcquired()
        } catch (failure: Throwable) {
            permit.release()
            throw failure
        }
        return true
    }

    override fun ensureHeld(): Boolean = !lost

    override fun release() {
        check(isHeld) { "release called while the lock is not held" }
        released.incrementAndGet()
        permit.release()
        failOnRelease?.let { throw it }
    }
}
