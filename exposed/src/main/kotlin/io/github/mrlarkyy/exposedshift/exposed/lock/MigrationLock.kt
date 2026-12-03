package io.github.mrlarkyy.exposedshift.exposed.lock

import kotlin.time.Duration

/**
 * Keeps two runners from migrating the same database at the same time. One instance guards one run: the runner
 * creates it, acquires it, and releases it on every path.
 *
 * An implementation owns the resources it acquires (connections, statements) and gives them back in [release].
 * It is used by a single thread and is not reentrant. [release] must work while the calling thread's interrupt
 * flag is set, because a run that was interrupted still has to give the lock back.
 *
 * A lock that holds a database session for its whole life needs a connection of its own; with a connection pool of
 * size one the run would wait for a connection that its own lock holds.
 */
internal interface MigrationLock {
    /**
     * Waits up to [timeout] for the lock.
     *
     * @return `true` when the lock is held, `false` when the time ran out.
     * @throws InterruptedException if the thread is interrupted while it waits.
     */
    fun acquire(timeout: Duration): Boolean

    /**
     * Checks that the lock is still held, for example that the database session behind it is alive.
     *
     * @return `true` when the lock is held, `false` when it was lost; a lost lock is no failure of this call.
     */
    fun ensureHeld(): Boolean

    /** Gives the lock back. Called once after a successful [acquire]. */
    fun release()
}
