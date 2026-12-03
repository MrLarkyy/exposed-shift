package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.lock.MigrationLockFactory
import io.github.mrlarkyy.exposedshift.exposed.lock.UnguardedMigrationLock
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.sql.Connection

/** A [MigrationDialect] that sends the script as one plain JDBC statement, so `?` and `;` reach the driver unchanged. */
internal class JdbcMigrationDialect(
    override val name: String,
    override val transactionalDdl: Boolean,
    override val lockFactory: MigrationLockFactory = UnguardedMigrationLock.Factory,
) : MigrationDialect {
    override fun executeScript(
        tx: JdbcTransaction,
        sql: String,
    ) {
        val connection =
            checkNotNull(tx.connection.connection as? Connection) {
                "The $name connection is not a java.sql.Connection"
            }
        connection.createStatement().use { it.execute(sql) }
    }
}
