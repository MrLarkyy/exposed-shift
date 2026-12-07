package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.lock.H2MigrationLock
import io.github.mrlarkyy.exposedshift.exposed.lock.MysqlNamedLock
import io.github.mrlarkyy.exposedshift.exposed.lock.PostgresAdvisoryLock
import io.github.mrlarkyy.exposedshift.exposed.lock.SqliteMigrationLock
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.OracleDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class MigrationDialectsTest {
    @Test
    fun `H2 resolves without transactional DDL`() {
        val dialect = MigrationDialects.of(newDatabase())
        assertFalse(dialect.transactionalDdl)
        assertTrue(dialect.name.isNotBlank())
    }

    @Test
    fun `the vendor types map to their DDL behaviour`() {
        assertTrue(MigrationDialects.of(PostgreSQLDialect()).transactionalDdl)
        assertFalse(MigrationDialects.of(H2Dialect()).transactionalDdl)
        assertFalse(MigrationDialects.of(MysqlDialect()).transactionalDdl)
        assertFalse(MigrationDialects.of(MariaDBDialect()).transactionalDdl)
    }

    @Test
    fun `every dialect with schemas accepts a qualified history table and SQLite does not`() {
        assertTrue(MigrationDialects.of(PostgreSQLDialect()).historySchemas)
        assertTrue(MigrationDialects.of(MysqlDialect()).historySchemas)
        assertTrue(MigrationDialects.of(MariaDBDialect()).historySchemas)
        assertTrue(MigrationDialects.of(H2Dialect()).historySchemas)
        assertFalse(MigrationDialects.of(SQLiteDialect()).historySchemas)
    }

    @Test
    fun `the vendor types carry their names`() {
        assertEquals("PostgreSQL", MigrationDialects.of(PostgreSQLDialect()).name)
        assertEquals("H2", MigrationDialects.of(H2Dialect()).name)
        assertEquals("MySQL", MigrationDialects.of(MysqlDialect()).name)
        assertEquals("MariaDB", MigrationDialects.of(MariaDBDialect()).name)
    }

    @Test
    fun `every supported dialect has the lock factory of its database system`() {
        assertSame(PostgresAdvisoryLock.Factory, MigrationDialects.of(PostgreSQLDialect()).lockFactory)
        assertIs<MysqlNamedLock.Factory>(MigrationDialects.of(MysqlDialect()).lockFactory)
        assertIs<MysqlNamedLock.Factory>(MigrationDialects.of(MariaDBDialect()).lockFactory)
        assertSame(H2MigrationLock.Factory, MigrationDialects.of(H2Dialect()).lockFactory)
        assertSame(SqliteMigrationLock.Factory, MigrationDialects.of(SQLiteDialect()).lockFactory)
    }

    @Test
    fun `MySQL and MariaDB create the history table as utf8mb4 and the others keep the database default`() {
        val options = "CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"
        assertEquals(options, MigrationDialects.of(MysqlDialect()).historyTableOptions)
        assertEquals(options, MigrationDialects.of(MariaDBDialect()).historyTableOptions)
        assertNull(MigrationDialects.of(PostgreSQLDialect()).historyTableOptions)
        assertNull(MigrationDialects.of(H2Dialect()).historyTableOptions)
        assertNull(MigrationDialects.of(SQLiteDialect()).historyTableOptions)
        assertNull(MigrationDialects.of(newDatabase()).historyTableOptions)
    }

    @Test
    fun `the H2 lock can be acquired and released`() {
        val lock = MigrationDialects.of(newDatabase()).lockFactory.create(newDatabase(), HistoryTableName.DEFAULT)
        assertTrue(lock.acquire(1.seconds))
        lock.release()
    }

    @Test
    fun `SQLite resolves to a transactional dialect named SQLite`() {
        val dialect = MigrationDialects.of(SQLiteDialect())
        assertEquals("SQLite", dialect.name)
        assertTrue(dialect.transactionalDdl)
    }

    @Test
    fun `an unsupported dialect is refused by name`() {
        val error = assertFailsWith<IllegalStateException> { MigrationDialects.of(OracleDialect()) }
        assertTrue(OracleDialect().name in checkNotNull(error.message))
    }

    @Test
    fun `an unregistered database type is refused by vendor without the URL`() {
        Database.registerJdbcDriver("jdbc:shiftunknown:", "org.h2.Driver", "shiftunknown")
        val database = disguisedDatabase("jdbc:shiftunknown:secret", "Fake")
        val error = assertFailsWith<IllegalStateException> { MigrationDialects.of(database) }
        val message = checkNotNull(error.message)
        assertTrue("shiftunknown" in message)
        assertFalse("jdbc:" in message || "secret" in message)
    }

    @Test
    fun `a database whose vendor cannot be resolved is refused without the URL`() {
        val database = disguisedDatabase("jdbc:shiftnovendor:secret", "Fake")
        val error = assertFailsWith<IllegalStateException> { MigrationDialects.of(database) }
        val message = checkNotNull(error.message)
        assertEquals("The database type is not supported", message)
    }

    private fun disguisedDatabase(
        url: String,
        driverName: String,
    ): Database {
        val h2Url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
        return Database.connect(getNewConnection = {
            val real = DriverManager.getConnection(h2Url)
            proxy<Connection> { method, args ->
                if (method.name == "getMetaData") {
                    val metadata = real.metaData
                    proxy<DatabaseMetaData> { inner, innerArgs ->
                        when (inner.name) {
                            "getURL" -> url
                            "getDriverName" -> driverName
                            else -> invoke(inner, metadata, innerArgs)
                        }
                    }
                } else {
                    invoke(method, real, args)
                }
            }
        })
    }

    private inline fun <reified T : Any> proxy(crossinline handler: (Method, Array<out Any?>?) -> Any?): T {
        val instance =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
                handler(method, args)
            }
        return T::class.java.cast(instance)
    }

    private fun invoke(
        method: Method,
        target: Any,
        args: Array<out Any?>?,
    ): Any? =
        try {
            method.invoke(target, *(args ?: emptyArray()))
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }

    @Test
    fun `a multi-statement script runs as one statement and keeps question marks`() {
        val database = newDatabase()
        val dialect = MigrationDialects.of(database)
        transaction(database) {
            dialect.executeScript(
                this,
                "CREATE TABLE notes (id INT, text VARCHAR(20)); INSERT INTO notes VALUES (1, 'why?'); INSERT INTO notes VALUES (2, 'b');",
            )
        }
        val texts =
            transaction(database) {
                exec("SELECT text FROM notes ORDER BY id") { rs ->
                    buildList { while (rs.next()) add(rs.getString(1)) }
                }
            }
        assertEquals(listOf("why?", "b"), texts)
    }
}
