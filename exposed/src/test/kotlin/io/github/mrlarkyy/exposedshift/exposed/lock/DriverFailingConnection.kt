package io.github.mrlarkyy.exposedshift.exposed.lock

import org.jetbrains.exposed.v1.jdbc.Database
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Wraps [real] so that the `Connection` methods named in [failing] throw an [SQLException] whose message holds
 * [SECRET], the way a driver message holds a file path; a failing `close` closes [real] first. Every other call goes
 * to [real].
 */
internal class DriverFailingConnection(
    private val real: Connection,
    private val failing: Set<String>,
) {
    val connection: Connection =
        Connection::class.java.cast(
            Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
                InvocationHandler { _, method, args ->
                    if (method.name in failing) {
                        if (method.name == "close") real.close()
                        throw SQLException("driver failure at $SECRET", SQL_STATE)
                    }
                    try {
                        method.invoke(real, *(args ?: emptyArray()))
                    } catch (failure: InvocationTargetException) {
                        throw failure.targetException
                    }
                },
            ),
        )

    /** A database whose only connection is this one; each lock opens it again, so use it for one acquire. */
    fun database(): Database = Database.connect(getNewConnection = { connection })

    companion object {
        const val SECRET = "/secret/path/app.db"
        const val SQL_STATE = "HY000"

        /** Asserts that [error] and everything suppressed in it carry no cause, no driver exception and no [SECRET]. */
        fun assertNoDriverDetail(error: Throwable) {
            assertFalse(error is SQLException, error.toString())
            assertNull(error.cause, error.toString())
            assertFalse(error.message.orEmpty().contains(SECRET), error.message)
            error.suppressed.forEach { assertNoDriverDetail(it) }
        }
    }
}
