package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaDriftSqliteTest {
    @TempDir
    lateinit var directory: Path

    private fun newDatabase(): Database =
        Database.connect("jdbc:sqlite:${directory.resolve("drift.db").toString().replace('\\', '/')}", driver = "org.sqlite.JDBC")

    private fun createSchema(
        database: Database,
        withQty: Boolean = true,
        qty: String = "qty INT DEFAULT 0 NOT NULL",
        title: String = "title VARCHAR(50) NOT NULL",
        body: String = "body TEXT NULL",
    ) {
        val statements =
            listOf(
                "CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, email VARCHAR(100) NOT NULL)",
                "CREATE UNIQUE INDEX users_email_unique ON users (email)",
                "CREATE TABLE items (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, user_id INT NOT NULL, $title, " +
                    "$body, active BOOLEAN DEFAULT 1 NOT NULL, price DECIMAL(10, 2) NOT NULL" +
                    (if (withQty) ", $qty" else "") +
                    ", CONSTRAINT fk_items_user_id__id FOREIGN KEY (user_id) REFERENCES users(id))",
            )
        transaction(database) { statements.forEach { exec(it) } }
    }

    @Test
    fun `a quoted column is matched by its name without quotes`() {
        DriftSupport.assertQuotedColumnsMatch(newDatabase())
    }

    @Test
    fun `a changed default of a backtick quoted column is reported`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE backticked_items (id INT NOT NULL PRIMARY KEY, " +
                    "\"`Title`\" VARCHAR(50) DEFAULT 'b' NOT NULL, \"`My Title`\" VARCHAR(50) NOT NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftBackticked))
        assertTrue(report.missingColumns.isEmpty() && report.unexpectedColumns.isEmpty(), report.toString())
        assertEquals(1, report.changedDefaults.size, report.toString())
    }

    @Test
    fun `a column with a dot in its name is its own column`() {
        DriftSupport.assertDottedColumnsMatch(newDatabase())
    }

    @Test
    fun `compare is clean for a matching schema, twice`() {
        val database = newDatabase()
        createSchema(database)
        val first = SchemaDrift.compare(database, DriftSupport.tables)
        assertTrue(first.isClean, first.toString())
        SchemaDrift.compare(database, DriftSupport.tables).assertNoDrift()
    }

    @Test
    fun `compare names a missing column`() {
        val database = newDatabase()
        createSchema(database, withQty = false)
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(listOf("items.qty"), report.missingColumns.map { it.lowercase() }, report.toString())
    }

    @Test
    fun `a changed column default is reported with table and column`() {
        val database = newDatabase()
        createSchema(database, qty = "qty INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertFalse(report.isClean)
        val text = report.toString()
        assertTrue(text.contains("Changed column defaults (1):"), text)
        assertTrue(text.contains("\"items.qty\": database \"1\", tables \"0\""), text)
        assertEquals(emptyList(), report.changedTypes, text)
        assertEquals(emptyList(), report.changedNullability, text)
    }

    @Test
    fun `check fails on a migration whose default differs`() {
        val report =
            SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-changed-default-sqlite"), DriftSupport.tables)
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items.qty"), error.message)
    }

    @Test
    fun `ignoreColumns hides a changed default`() {
        val database = newDatabase()
        createSchema(database, qty = "qty INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.qty") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a changed default is found whatever the case of the column name`() {
        val database = newDatabase()
        createSchema(database, qty = "QTY INT DEFAULT 1 NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(1, report.toString().lines().count { it.contains("database \"1\"") }, report.toString())
    }

    @Test
    fun `equal defaults written differently are clean`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_defaults (" +
                    "id INTEGER NOT NULL, count INT DEFAULT (5) NOT NULL, ratio DECIMAL(10, 2) DEFAULT 1.5 NOT NULL, " +
                    "label VARCHAR(20) DEFAULT \"abc\" NOT NULL, quoted VARCHAR(20) DEFAULT \"it's\" NOT NULL, " +
                    "enabled BOOLEAN DEFAULT TRUE NOT NULL, disabled BOOLEAN DEFAULT (0) NOT NULL, " +
                    "delta BIGINT DEFAULT (-3) NOT NULL, blank VARCHAR(20) DEFAULT '' NOT NULL, maybe VARCHAR(20) NULL, " +
                    "client VARCHAR(20) NOT NULL, stamp VARCHAR(30) DEFAULT current_timestamp NOT NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftDefaults))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a default on one side only is reported in both directions`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE one_sided (a INT DEFAULT 1 NOT NULL, b INT NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftOneSided))
        val text = report.toString()
        assertTrue(text.contains("\"one_sided.a\": database \"1\", tables none"), text)
        assertTrue(text.contains("\"one_sided.b\": database none, tables \"2\""), text)
        assertEquals(2, report.changedDefaults.size, text)
        assertEquals(emptyList(), report.changedTypes, text)
        assertEquals(emptyList(), report.changedNullability, text)
    }

    @Test
    fun `a database generated column keeps its live default and is skipped`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_generated (g INT DEFAULT 1 NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftGenerated))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a changed default of a schema qualified table is reported`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_qualified (q INT DEFAULT 1 NOT NULL)") }
        val text = SchemaDrift.compare(database, listOf(DriftQualified)).toString()
        assertTrue(text.contains("database \"1\", tables \"2\""), text)
    }

    @Test
    fun `check migrates and compares on SQLite`() {
        val report = SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-match-sqlite"), DriftSupport.tables)
        assertTrue(report.isClean, report.toString())
        assertEquals(emptyList(), report.changedTypes)
        assertEquals(emptyList(), report.changedNullability)
    }

    @Test
    fun `a column that became nullable is reported with table and column`() {
        val database = newDatabase()
        createSchema(database, title = "title VARCHAR(50) NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(listOf("\"items.title\": database NULL, tables NOT NULL"), report.changedNullability, report.toString())
        assertEquals(emptyList(), report.changedTypes)
        assertEquals(emptyList(), report.changedDefaults)
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items.title"), error.message)
    }

    @Test
    fun `a column that became not null is reported with table and column`() {
        val database = newDatabase()
        createSchema(database, body = "body TEXT NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(listOf("\"items.body\": database NOT NULL, tables NULL"), report.changedNullability, report.toString())
    }

    @Test
    fun `check fails on a migration whose nullability differs`() {
        val report =
            SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-changed-nullability-sqlite"), DriftSupport.tables)
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items.title"), error.message)
    }

    @Test
    fun `a changed type affinity is reported with both types`() {
        val database = newDatabase()
        createSchema(database, qty = "qty TEXT DEFAULT '0' NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        val line = report.changedTypes.singleOrNull()
        assertTrue(line != null && line.contains("items.qty"), report.toString())
        assertTrue(line.contains("\"TEXT\" (TEXT affinity)"), line)
        assertTrue(line.contains("\"INT\" (INTEGER affinity)") || line.contains("\"INTEGER\" (INTEGER affinity)"), line)
        assertEquals(emptyList(), report.changedNullability)
    }

    @Test
    fun `check fails on a migration whose type differs`() {
        val report = SchemaDrift.check(newDatabase(), DriftSupport.registry("db/drift-changed-type-sqlite"), DriftSupport.tables)
        assertTrue(report.changedTypes.any { it.contains("items.qty") }, report.toString())
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items.qty"), error.message)
    }

    @Test
    fun `type spellings of the same affinity are clean`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_types (small INTEGER NOT NULL, big INT8 NOT NULL, tiny TINYINT NOT NULL, " +
                    "name NVARCHAR(10) NOT NULL, body CLOB NOT NULL, flag NUMERIC NOT NULL, amount NUMERIC(5) NOT NULL, " +
                    "ratio FLOAT NOT NULL, single DATE NOT NULL, raw BINARY(16) NOT NULL, letter TEXT NOT NULL, " +
                    "token VARBINARY(16) NOT NULL, kind TEXT NOT NULL, maybe TEXT NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftTypes))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `INTEGER and NUMERIC affinity are the same for a bool column`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_types (small INTEGER NOT NULL, big INTEGER NOT NULL, tiny INTEGER NOT NULL, " +
                    "name TEXT NOT NULL, body TEXT NOT NULL, flag INTEGER NOT NULL, amount NUMERIC NOT NULL, " +
                    "ratio REAL NOT NULL, single NUMERIC NOT NULL, raw NUMERIC NOT NULL, letter TEXT NOT NULL, " +
                    "token NUMERIC NOT NULL, kind TEXT NOT NULL, maybe TEXT NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftTypes))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `REAL for float and BLOB for binary and uuid are reported`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_types (small INTEGER NOT NULL, big BIGINT NOT NULL, tiny TINYINT NOT NULL, " +
                    "name VARCHAR(50) NOT NULL, body TEXT NOT NULL, flag BOOLEAN NOT NULL, amount DECIMAL(10, 2) NOT NULL, " +
                    "ratio DOUBLE NOT NULL, single REAL NOT NULL, raw BLOB NOT NULL, letter CHAR(1) NOT NULL, " +
                    "token BLOB NOT NULL, kind VARCHAR(20) NOT NULL, maybe VARCHAR(20) NULL)",
            )
        }
        val report = SchemaDrift.compare(database, listOf(DriftTypes))
        assertEquals(3, report.changedTypes.size, report.toString())
        val real = "\"REAL\" (REAL affinity)"
        val blob = "\"BLOB\" (BLOB affinity)"
        for ((column, text) in listOf("single" to real, "raw" to blob, "token" to blob)) {
            val line = report.changedTypes.singleOrNull { it.contains("drift_types.$column") }
            assertTrue(line != null && line.contains(text), report.toString())
        }
        assertEquals(emptyList(), report.changedNullability, report.toString())
    }

    @Test
    fun `an autoincrement key that is not a rowid alias is reported`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE users (id BIGINT NOT NULL PRIMARY KEY, email VARCHAR(100) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftUsers))
        val line = report.changedTypes.singleOrNull()
        assertTrue(line != null && line.contains("users.id"), report.toString())
        assertTrue(line.contains("not an INTEGER PRIMARY KEY"), report.toString())
        assertEquals(emptyList(), report.changedNullability, report.toString())
    }

    @Test
    fun `an autoincrement key that is not a rowid alias is reported without NOT NULL too`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE users (id BIGINT PRIMARY KEY, email VARCHAR(100) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftUsers))
        assertEquals(1, report.changedTypes.size, report.toString())
    }

    @Test
    fun `an INTEGER primary key with DESC is not a rowid alias`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE users (id INTEGER PRIMARY KEY DESC, email VARCHAR(100) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftUsers))
        assertEquals(1, report.changedTypes.size, report.toString())
        assertTrue(report.changedTypes.single().contains("not an INTEGER PRIMARY KEY"), report.toString())
    }

    @Test
    fun `an INTEGER primary key with DESC is reported as nullable when the table is not auto incremented`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_keyed (id INTEGER PRIMARY KEY DESC, code VARCHAR(20) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftKeyed))
        assertEquals(listOf("\"drift_keyed.id\": database NULL, tables NOT NULL"), report.changedNullability, report.toString())
    }

    @Test
    fun `an INTEGER PRIMARY KEY AUTOINCREMENT and a plain INTEGER PRIMARY KEY are clean for an autoincrement key`() {
        val keys = listOf("INTEGER PRIMARY KEY AUTOINCREMENT", "INTEGER PRIMARY KEY", "integer primary key")
        for ((index, key) in keys.withIndex()) {
            val file = directory.resolve("key-$index.db").toString().replace('\\', '/')
            val database = Database.connect("jdbc:sqlite:$file", driver = "org.sqlite.JDBC")
            transaction(database) {
                exec("CREATE TABLE users (id $key, email VARCHAR(100) NOT NULL)")
                exec("CREATE UNIQUE INDEX users_email_unique ON users (email)")
            }
            val report = SchemaDrift.compare(database, listOf(DriftUsers))
            assertTrue(report.isClean, "$key: $report")
        }
    }

    @Test
    fun `the schema Exposed creates itself is clean`() {
        val database = newDatabase()
        val tables =
            listOf(
                DriftUsers,
                DriftItems,
                DriftNotes,
                DriftComments,
                DriftReplies,
                DriftDefaults,
                DriftOneSided,
                DriftTypes,
                DriftKeyed,
                DriftLongIds,
            )
        transaction(database) { SchemaUtils.create(*tables.toTypedArray()) }
        val report = SchemaDrift.compare(database, tables)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `an autoincrement key without NOT NULL is clean`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, email VARCHAR(100) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftUsers))
        assertEquals(emptyList(), report.changedNullability, report.toString())
        assertEquals(emptyList(), report.changedTypes, report.toString())
    }

    @Test
    fun `an INTEGER primary key without NOT NULL is clean`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_keyed (id INTEGER PRIMARY KEY, code VARCHAR(20) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftKeyed))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a primary key that is not a rowid alias and lacks NOT NULL is reported`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_keyed (id INT PRIMARY KEY, code VARCHAR(20) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftKeyed))
        assertEquals(listOf("\"drift_keyed.id\": database NULL, tables NOT NULL"), report.changedNullability, report.toString())
        assertEquals(emptyList(), report.changedTypes)
    }

    @Test
    fun `a WITHOUT ROWID primary key is clean`() {
        val database = newDatabase()
        transaction(database) {
            exec("CREATE TABLE drift_keyed (id INT, code VARCHAR(20) NOT NULL, PRIMARY KEY (id)) WITHOUT ROWID")
        }
        val report = SchemaDrift.compare(database, listOf(DriftKeyed))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a STRICT table with an INTEGER primary key is clean`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_keyed (id INTEGER PRIMARY KEY, code TEXT NOT NULL) STRICT") }
        val report = SchemaDrift.compare(database, listOf(DriftKeyed))
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `ignoreColumns hides a changed type and a changed nullability`() {
        val database = newDatabase()
        createSchema(database, qty = "qty TEXT DEFAULT '0' NOT NULL", title = "title VARCHAR(50) NULL")
        val both = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.qty", "items.title") }
        assertTrue(both.isClean, both.toString())
        val onlyType = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.qty") }
        assertEquals(emptyList(), onlyType.changedTypes, onlyType.toString())
        assertEquals(1, onlyType.changedNullability.size, onlyType.toString())
        val onlyNullability = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.title") }
        assertEquals(emptyList(), onlyNullability.changedNullability, onlyNullability.toString())
        assertEquals(1, onlyNullability.changedTypes.size, onlyNullability.toString())
    }

    @Test
    fun `ignoreColumnTypes hides only the type`() {
        val database = newDatabase()
        createSchema(database, qty = "qty TEXT DEFAULT '5' NULL")
        val control = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(1, control.changedTypes.size, control.toString())
        assertEquals(1, control.changedNullability.size, control.toString())
        assertEquals(1, control.changedDefaults.size, control.toString())
        val report = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumnTypes("items.qty") }
        assertEquals(emptyList(), report.changedTypes, report.toString())
        assertEquals(1, report.changedNullability.size, report.toString())
        assertTrue(report.changedNullability.single().contains("items.qty"), report.toString())
        assertEquals(1, report.changedDefaults.size, report.toString())
        assertTrue(report.changedDefaults.single().contains("items.qty"), report.toString())
    }

    @Test
    fun `an unexpected column is reported unless it is ignored`() {
        val database = newDatabase()
        createSchema(database, body = "body TEXT NULL, extra TEXT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(listOf("items.extra"), report.unexpectedColumns.map { it.lowercase() }, report.toString())
        val ignored = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumns("items.extra") }
        assertEquals(emptyList(), ignored.unexpectedColumns, ignored.toString())
        assertTrue(ignored.isClean, ignored.toString())
    }

    @Test
    fun `ignoreColumnTypes on an undeclared column is refused`() {
        val database = newDatabase()
        createSchema(database, body = "body TEXT NULL, extra TEXT NULL")
        val error =
            assertFailsWith<IllegalArgumentException> {
                SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumnTypes("items.extra") }
            }
        assertTrue(error.message.orEmpty().contains("\"items.extra\""), error.message)
    }

    @Test
    fun `ignoreColumnTypes accepts BLOB for uuid and binary`() {
        val database = newDatabase()
        transaction(database) {
            exec(
                "CREATE TABLE drift_types (small INTEGER NOT NULL, big BIGINT NOT NULL, tiny TINYINT NOT NULL, " +
                    "name VARCHAR(50) NOT NULL, body TEXT NOT NULL, flag BOOLEAN NOT NULL, amount DECIMAL(10, 2) NOT NULL, " +
                    "ratio DOUBLE NOT NULL, single REAL NOT NULL, raw BLOB NOT NULL, letter CHAR(1) NOT NULL, " +
                    "token BLOB NOT NULL, kind VARCHAR(20) NOT NULL, maybe VARCHAR(20) NULL)",
            )
        }
        val report =
            SchemaDrift.compare(database, listOf(DriftTypes)) {
                ignoreColumnTypes("drift_types.single", "drift_types.raw", "drift_types.token")
            }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `ignoreColumnTypes hides the rowid alias line`() {
        val database = newDatabase()
        transaction(database) {
            exec("CREATE TABLE users (id BIGINT NOT NULL PRIMARY KEY, email VARCHAR(100) NOT NULL)")
            exec("CREATE UNIQUE INDEX users_email ON users (email)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftUsers)) { ignoreColumnTypes("users.id") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `ignoreColumnTypes keeps missing columns and matches case-insensitively`() {
        val missing = newDatabase()
        createSchema(missing, withQty = false)
        val report = SchemaDrift.compare(missing, DriftSupport.tables) { ignoreColumnTypes("ITEMS.QTY") }
        assertEquals(listOf("items.qty"), report.missingColumns.map { it.lowercase() }, report.toString())

        directory.resolve("drift.db").toFile().delete()
        val database = newDatabase()
        createSchema(database, qty = "QTY TEXT DEFAULT '0' NOT NULL")
        val typed = SchemaDrift.compare(database, DriftSupport.tables) { ignoreColumnTypes("Items.Qty") }
        assertEquals(emptyList(), typed.changedTypes, typed.toString())
    }

    @Test
    fun `ignoreColumns and ignoreColumnTypes on one column`() {
        val database = newDatabase()
        createSchema(database, qty = "qty TEXT DEFAULT '5' NULL")
        val report =
            SchemaDrift.compare(database, DriftSupport.tables) {
                ignoreColumns("items.qty")
                ignoreColumnTypes("items.qty")
            }
        assertEquals(emptyList(), report.changedTypes, report.toString())
        assertEquals(emptyList(), report.changedNullability, report.toString())
        assertEquals(emptyList(), report.changedDefaults, report.toString())
    }

    @Test
    fun `ignoreTables hides the type and nullability of a table`() {
        val database = newDatabase()
        createSchema(database, qty = "qty TEXT DEFAULT '0' NOT NULL", title = "title VARCHAR(50) NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables) { ignoreTables("items") }
        assertEquals(emptyList(), report.changedTypes, report.toString())
        assertEquals(emptyList(), report.changedNullability, report.toString())
    }

    @Test
    fun `a view is never compared`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE VIEW items AS SELECT 1 AS id, 'x' AS title") }
        val report = SchemaDrift.compare(database, listOf(DriftItems))
        assertTrue(report.missingTables.any { it.equals("items", ignoreCase = true) }, report.toString())
        assertEquals(emptyList(), report.changedTypes, report.toString())
        assertEquals(emptyList(), report.changedNullability, report.toString())
    }

    @Test
    fun `a changed type is found whatever the case of the column name`() {
        val database = newDatabase()
        createSchema(database, qty = "QTY TEXT DEFAULT '0' NOT NULL")
        val report = SchemaDrift.compare(database, DriftSupport.tables)
        assertEquals(1, report.changedTypes.size, report.toString())
    }

    @Test
    fun `a changed type of a schema qualified table is reported`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_qualified (q TEXT DEFAULT 2 NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftQualified))
        assertEquals(1, report.changedTypes.size, report.toString())
        assertTrue(report.changedTypes.single().contains("drift_qualified.q"), report.toString())
    }

    @Test
    fun `a schema qualified INTEGER PRIMARY KEY is a rowid alias`() {
        val database = newDatabase()
        transaction(database) { exec("CREATE TABLE drift_qualified_keyed (id INTEGER PRIMARY KEY, label VARCHAR(20) NOT NULL)") }
        val report = SchemaDrift.compare(database, listOf(DriftQualifiedKeyed))
        assertEquals(emptyList(), report.changedTypes, report.toString())
        assertEquals(emptyList(), report.changedNullability, report.toString())
    }

    @Test
    fun `a schema qualified INTEGER PRIMARY KEY DESC is not a rowid alias`() {
        val database = newDatabase()
        transaction(database) {
            exec("CREATE TABLE drift_qualified_keyed (id INTEGER PRIMARY KEY DESC, label VARCHAR(20) NOT NULL)")
        }
        val report = SchemaDrift.compare(database, listOf(DriftQualifiedKeyed))
        val line = report.changedTypes.singleOrNull()
        assertTrue(line != null && line.contains("not an INTEGER PRIMARY KEY"), report.toString())
    }
}
