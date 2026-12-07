package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.sql.Connection

/**
 * A [MigrationDialect] that sends the script through plain JDBC statements, so `?` and `;` reach the driver unchanged.
 * With a [splitter] the script goes statement by statement, which spares a driver flag such as `allowMultiQueries`;
 * without one, or when the splitter returns `null`, it is one statement.
 */
internal class JdbcMigrationDialect(
    override val name: String,
    override val transactionalDdl: Boolean,
    override val lockFactory: MigrationLockFactory,
    override val historyTableOptions: String? = null,
    override val qualifiedHistoryProbe: Boolean = false,
    override val upperCaseIdentifiers: Boolean = false,
    override val historySchemas: Boolean = true,
    private val splitter: ((String) -> List<ScriptStatement>?)? = null,
) : MigrationDialect {
    override fun checkScript(sql: String) {
        splitter?.invoke(sql)
    }

    override fun executeScript(
        tx: JdbcTransaction,
        sql: String,
    ) {
        val connection =
            checkNotNull(tx.connection.connection as? Connection) {
                "The $name connection is not a java.sql.Connection"
            }
        executeOn(connection, sql)
    }

    internal fun executeOn(
        connection: Connection,
        sql: String,
    ) {
        val statements = splitter?.invoke(sql)
        connection.createStatement().use { statement ->
            if (statements == null) {
                statement.execute(sql)
                return
            }
            for (part in statements) {
                try {
                    statement.execute(part.text)
                } catch (e: Exception) {
                    e.addSuppressed(FailingStatement(part.start))
                    throw e
                }
            }
        }
    }
}
