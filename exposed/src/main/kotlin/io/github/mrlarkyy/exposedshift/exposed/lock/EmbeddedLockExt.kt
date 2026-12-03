package io.github.mrlarkyy.exposedshift.exposed.lock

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
