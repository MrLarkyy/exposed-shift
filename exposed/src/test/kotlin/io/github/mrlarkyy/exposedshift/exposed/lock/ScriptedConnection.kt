package io.github.mrlarkyy.exposedshift.exposed.lock

import org.jetbrains.exposed.v1.jdbc.Database
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException

/**
 * A `java.sql.Connection` that answers each statement from [script], matched by a fragment of the SQL, and records
 * `close` and `abort` calls in [events]. Nothing else is supported.
 */
internal class ScriptedConnection(
    private val script: Map<String, Answer>,
    private val closeFails: Boolean = false,
) {
    val events: MutableList<String> = mutableListOf()

    val connection: Connection =
        proxy(Connection::class.java) { method, args ->
            when (method.name) {
                "prepareStatement" -> {
                    statement(args?.get(0) as String)
                }

                "close" -> {
                    events.add("close")
                    if (closeFails) throw SQLException("close failed", "08003")
                }

                "abort" -> {
                    events.add("abort")
                }

                "setAutoCommit" -> {
                    Unit
                }

                "isClosed" -> {
                    events.contains("close")
                }

                else -> {
                    throw UnsupportedOperationException("Connection.${method.name}")
                }
            }
        }

    /** A database whose only connection is this one; each lock opens it again, so use it for one lock. */
    fun database(): Database = Database.connect(getNewConnection = { connection })

    private fun statement(sql: String): PreparedStatement {
        val answer =
            script.entries.firstOrNull { sql.contains(it.key) }?.value
                ?: throw UnsupportedOperationException("no scripted answer for: $sql")
        return proxy(PreparedStatement::class.java) { method, _ ->
            when (method.name) {
                "setObject", "close" -> {
                    Unit
                }

                "executeQuery" -> {
                    if (answer is Answer.Failure) throw SQLException("scripted failure", answer.sqlState)
                    rows(answer)
                }

                else -> {
                    throw UnsupportedOperationException("PreparedStatement.${method.name}")
                }
            }
        }
    }

    private fun rows(answer: Answer): ResultSet {
        var position = 0
        val value = (answer as? Answer.Row)?.value
        return proxy(ResultSet::class.java) { method, _ ->
            when (method.name) {
                "next" -> {
                    answer is Answer.Row && position++ == 0
                }

                "getString" -> {
                    value as String?
                }

                "getBoolean" -> {
                    value as? Boolean ?: false
                }

                "getInt" -> {
                    value as? Int ?: 0
                }

                "wasNull" -> {
                    value == null
                }

                "close" -> {
                    Unit
                }

                else -> {
                    throw UnsupportedOperationException("ResultSet.${method.name}")
                }
            }
        }
    }

    private fun <T> proxy(
        type: Class<T>,
        handler: (java.lang.reflect.Method, Array<Any?>?) -> Any?,
    ): T {
        val invocation =
            InvocationHandler { _, method, args ->
                try {
                    handler(method, args)
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                }
            }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), invocation))
    }
}
