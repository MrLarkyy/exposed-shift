package io.github.mrlarkyy.exposedshift.exposed.lock

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val firstPause = 10.milliseconds
private val longestPause = 200.milliseconds

/**
 * Calls [attempt] until it returns `true` or [timeout] has passed, and reports whether it succeeded.
 *
 * [attempt] runs at least once, even with a zero [timeout]. The pause between attempts grows from 10 ms to 200 ms
 * and never reaches past the deadline, which is measured with the monotonic clock.
 *
 * @throws InterruptedException if the thread is interrupted while it pauses; the interrupt flag is cleared then.
 */
internal fun pollUntilDeadline(
    timeout: Duration,
    attempt: () -> Boolean,
): Boolean {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds.coerceAtLeast(0)
    var pause = firstPause
    while (!attempt()) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) return false
        val sleepNanos = minOf(pause.inWholeNanoseconds, remaining)
        Thread.sleep(sleepNanos / NANOS_PER_MILLI, (sleepNanos % NANOS_PER_MILLI).toInt())
        pause = minOf(pause * 2, longestPause)
    }
    return true
}

/**
 * Runs [block] with the interrupt flag of the current thread cleared, then sets it again if it was set.
 *
 * Database drivers and file channels fail or close themselves on an interrupted thread, so giving a lock back
 * has to run without the flag.
 */
internal inline fun <T> keepingInterruptCleared(block: () -> T): T {
    val wasInterrupted = Thread.interrupted()
    try {
        return block()
    } finally {
        if (wasInterrupted) Thread.currentThread().interrupt()
    }
}

private const val NANOS_PER_MILLI = 1_000_000L
