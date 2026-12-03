package io.github.mrlarkyy.exposedshift.exposed.dialect

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.MariaDBDialect
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.core.vendors.OracleDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun `the vendor types carry their names`() {
        assertEquals("PostgreSQL", MigrationDialects.of(PostgreSQLDialect()).name)
        assertEquals("H2", MigrationDialects.of(H2Dialect()).name)
        assertEquals("MySQL", MigrationDialects.of(MysqlDialect()).name)
        assertEquals("MariaDB", MigrationDialects.of(MariaDBDialect()).name)
    }

    @Test
    fun `SQLite is refused as not supported yet`() {
        val error = assertFailsWith<IllegalStateException> { MigrationDialects.of(SQLiteDialect()) }
        assertEquals("SQLite is not supported yet", error.message)
    }

    @Test
    fun `an unsupported dialect is refused by name`() {
        val error = assertFailsWith<IllegalStateException> { MigrationDialects.of(OracleDialect()) }
        assertTrue(OracleDialect().name in checkNotNull(error.message))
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
