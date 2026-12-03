package io.github.mrlarkyy.exposedshift.exposed.lock

import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val FIRST_PAUSE = 10.milliseconds
private val LONGEST_PAUSE = 250.milliseconds

/**
 * Calls [attempt] until it returns `true` or [timeout] has passed. At least one attempt is made, also for a zero
 * timeout, and one more right at the deadline. The pause between attempts starts at 10 ms, doubles up to 250 ms and
 * never goes past the deadline.
 *
 * [nanoTime] and [sleep] (in nanoseconds) are parameters so that a test can drive a fake clock.
 *
 * @return `true` when an attempt succeeded, `false` when the time ran out.
 * @throws InterruptedException if the thread is interrupted while it sleeps; the lock is not held then.
 */
internal fun pollUntil(
    timeout: Duration,
    nanoTime: () -> Long = System::nanoTime,
    sleep: (Long) -> Unit = { TimeUnit.NANOSECONDS.sleep(it) },
    attempt: () -> Boolean,
): Boolean {
    val start = nanoTime()
    val limit = timeout.inWholeNanoseconds.coerceAtLeast(0)
    var pause = FIRST_PAUSE.inWholeNanoseconds
    while (true) {
        if (attempt()) return true
        val remaining = limit - (nanoTime() - start)
        if (remaining <= 0) return false
        sleep(minOf(pause, remaining))
        pause = minOf(pause * 2, LONGEST_PAUSE.inWholeNanoseconds)
    }
}
