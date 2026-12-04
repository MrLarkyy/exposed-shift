package io.github.mrlarkyy.exposedshift.exposed.lock

import java.sql.SQLException

/**
 * An [IllegalStateException] for a failed lock step that names [what], the SQLState of [failure] and the class of its
 * cause, never the driver message, which may hold file paths, host names or credentials; the driver exception is not
 * kept as the cause.
 */
internal fun lockFailure(
    what: String,
    failure: Throwable,
): IllegalStateException = IllegalStateException("$what (${describe(failure)})")

/** The SQLState of [failure] and the class name of its cause, without any driver message. */
internal fun describe(failure: Throwable): String {
    val state = "SQLState ${(failure as? SQLException)?.sqlState ?: "unknown"}"
    val cause = failure.cause ?: return state
    return "$state, cause ${cause.javaClass.name}"
}
