package io.github.mrlarkyy.exposedshift.exposed.lock

import java.sql.SQLException

/**
 * An [IllegalStateException] for a failed lock step that names [what] and the SQLState of [failure], never the driver
 * message, which may hold file paths, host names or credentials; the driver exception is not kept as the cause.
 */
internal fun lockFailure(
    what: String,
    failure: Throwable,
): IllegalStateException = IllegalStateException("$what (SQLState ${(failure as? SQLException)?.sqlState ?: "unknown"})")
