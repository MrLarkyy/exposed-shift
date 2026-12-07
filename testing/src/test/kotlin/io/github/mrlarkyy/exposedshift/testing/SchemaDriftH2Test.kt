package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchemaDriftH2Test {
    private val tables = DriftSupport.tables

    private fun check(
        location: String,
        configure: SchemaDriftOptions.() -> Unit = {},
    ): SchemaDriftReport = SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry(location), tables, configure)

    @Test
    fun `migrations that match the tables are clean`() {
        val report = check("db/drift-match")
        assertTrue(report.isClean, report.toString())
        report.assertNoDrift()
    }

    @Test
    fun `comparing the migrated database again is clean`() {
        val database = DriftSupport.newH2()
        SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables).assertNoDrift()
        SchemaDrift.compare(database, tables).assertNoDrift()
        SchemaDrift.compare(database, tables).assertNoDrift()
    }

    @Test
    fun `a second fresh database is clean again`() {
        repeat(2) { check("db/drift-match").assertNoDrift() }
    }

    @Test
    fun `a table a later run creates is seen by exists and compare on the same Database`() {
        val database = DriftSupport.newH2()
        Shift.configure(database, DriftSupport.registry("db/drift-stepwise")).migrate()
        val before = transaction(database) { SchemaUtils.listTables() }
        assertTrue(before.any { it.endsWith("USERS", ignoreCase = true) }, before.toString())
        assertFalse(before.any { it.endsWith("ITEMS", ignoreCase = true) }, before.toString())
        assertFalse(transaction(database) { DriftItems.exists() })

        Shift.configure(database, DriftSupport.registry("db/drift-match")).migrate()

        assertTrue(transaction(database) { DriftItems.exists() })
        SchemaDrift.compare(database, tables).assertNoDrift()
    }

    @Test
    fun `compare sees a table another Database object created after this one looked`() {
        val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1"
        val first = Database.connect(url, driver = "org.h2.Driver")
        val second = Database.connect(url, driver = "org.h2.Driver")
        Shift.configure(first, DriftSupport.registry("db/drift-stepwise")).migrate()
        assertFalse(transaction(first) { DriftItems.exists() })

        Shift.configure(second, DriftSupport.registry("db/drift-match")).migrate()

        SchemaDrift.compare(first, tables).assertNoDrift()
    }

    @Test
    fun `a table the migrations do not create is named`() {
        val report = check("db/drift-missing-table")
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().equals("items", ignoreCase = true))
        assertTrue(report.statements.isNotEmpty())
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items", ignoreCase = true))
    }

    @Test
    fun `a column the migrations do not create is named with its table`() {
        val report = check("db/drift-missing-column")
        assertEquals(listOf("ITEMS.QTY"), report.missingColumns.map { it.uppercase() }, report.toString())
        assertTrue(report.missingTables.isEmpty())
        assertTrue(report.statements.any { it.contains("qty", ignoreCase = true) })
    }

    @Test
    fun `a changed column default is reported with its column`() {
        val report = check("db/drift-changed-default")
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.isEmpty(), report.toString())
        assertTrue(report.statements.any { it.contains("qty", ignoreCase = true) }, report.toString())
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("qty", ignoreCase = true), error.message)
    }

    @Test
    fun `the history table is not reported although it exists`() {
        val database = DriftSupport.newH2()
        SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables).assertNoDrift()
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertTrue(existing.any { it.endsWith("schema_history", ignoreCase = true) })
    }

    @Test
    fun `the lock table of the runner is not reported although it exists`() {
        val database = DriftSupport.newH2()
        SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables).assertNoDrift()
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertTrue(existing.any { it.endsWith("schema_history_lock", ignoreCase = true) }, existing.toString())
        SchemaDrift.compare(database, tables).assertNoDrift()
    }

    @Test
    fun `the lock table of a custom history table is ignored`() {
        val database = DriftSupport.newH2()
        SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables) { historyTable = "my_history" }.assertNoDrift()
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertTrue(existing.any { it.endsWith("my_history_lock", ignoreCase = true) }, existing.toString())
        SchemaDrift.compare(database, tables) { historyTable = "my_history" }.assertNoDrift()
    }

    @Test
    fun `a declared table named like the lock table is still compared`() {
        val declaredLock =
            object : Table("schema_history_lock") {
                val id = integer("id")
            }
        val report = SchemaDrift.compare(DriftSupport.newH2(), listOf(declaredLock))
        assertEquals(listOf("schema_history_lock"), report.missingTables.map { it.lowercase().substringAfterLast('.') })
    }

    @Test
    fun `a custom history table is ignored`() {
        check("db/drift-match") { historyTable = "my_history" }.assertNoDrift()
    }

    @Test
    fun `an extra table is reported unless it is ignored`() {
        val report = check("db/drift-extra-table")
        assertEquals(listOf("EXTRA_STUFF"), report.unexpectedTables.map { it.uppercase().substringAfterLast('.') })
        check("db/drift-extra-table") { ignoreTables("Extra_Stuff") }.assertNoDrift()
    }

    @Test
    fun `an ignored column is not reported`() {
        check("db/drift-missing-column") { ignoreColumns("items.qty") }.assertNoDrift()
    }

    @Test
    fun `an ignored declared table is not compared`() {
        val report = check("db/drift-missing-table") { ignoreTables("items") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a database with tables is refused before anything is applied`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE other (id INT)") }
        val error =
            assertFailsWith<IllegalStateException> {
                SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables)
            }
        assertTrue(error.message.orEmpty().contains("empty database"))
        assertFalse(error.message.orEmpty().contains("jdbc:"))
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertEquals(listOf("OTHER"), existing.map { it.uppercase().substringAfterLast('.') })
    }

    @Test
    fun `a quoted column is matched by its name without quotes`() {
        DriftSupport.assertQuotedColumnsMatch(DriftSupport.newH2())
    }

    @Test
    fun `a quoted mixed-case column must match its live name exactly`() {
        DriftSupport.assertCaseOfQuotedColumnsIsKept(DriftSupport.newH2(), DriftSupport.newH2())
    }

    @Test
    fun `columns that differ only in case are both compared`() {
        DriftSupport.assertCaseVariantsAreNotMerged(DriftSupport.newH2(), DriftSupport.newH2())
    }

    @Test
    fun `a table without columns has every declared column missing`() {
        DriftSupport.assertTableWithoutColumnsIsReported(DriftSupport.newH2())
    }

    @Test
    fun `an unquoted column matches only its upper-case live name`() {
        DriftSupport.assertUnquotedColumnMatchesOnlyItsFoldedName(DriftSupport.newH2(), DriftSupport.newH2(), DriftSupport.newH2())
    }

    @Test
    fun `a live table that differs only in case fails naming the declared table`() {
        DriftSupport.assertTableInAnotherCaseIsNamed(DriftSupport.newH2(), DriftSupport.newH2(), "cased_items")
    }

    @Test
    fun `a column with a dot in its name is its own column`() {
        DriftSupport.assertDottedColumnsMatch(DriftSupport.newH2())
    }

    @Test
    fun `a database whose only extra table is ignored is accepted`() {
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE other (id INT)") }
        val report =
            SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables) { ignoreTables("other") }
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `an invalid ignore specification is refused`() {
        val database = DriftSupport.newH2()
        listOf("items", ".qty", "items.", " . ").forEach { spec ->
            assertFailsWith<IllegalArgumentException>(spec) { SchemaDrift.compare(database, tables) { ignoreColumns(spec) } }
        }
        assertFailsWith<IllegalArgumentException> { SchemaDrift.compare(database, tables) { ignoreTables(" ") } }
        listOf("items", ".qty", "items.", " . ").forEach { spec ->
            val error =
                assertFailsWith<IllegalArgumentException>(spec) {
                    SchemaDrift.compare(database, tables) { ignoreColumnTypes(spec) }
                }
            assertTrue(error.message.orEmpty().startsWith("ignoreColumnTypes:"), error.message)
        }
    }

    @Test
    fun `an ignore entry that matches nothing is refused and named`() {
        fun refused(configure: SchemaDriftOptions.() -> Unit): String =
            assertFailsWith<IllegalArgumentException> { check("db/drift-match", configure) }.message.orEmpty()

        assertTrue(refused { ignoreTables("no_such") }.contains("ignoreTables \"no_such\""))
        assertTrue(refused { ignoreColumns("items.no_such") }.contains("ignoreColumns \"items.no_such\""))
        assertTrue(refused { ignoreColumns("no_such.qty") }.contains("ignoreColumns \"no_such.qty\""))
        assertTrue(refused { ignoreColumnTypes("items.no_such") }.contains("ignoreColumnTypes \"items.no_such\""))
        val all =
            refused {
                ignoreColumnTypes("items.c")
                ignoreColumns("items.b")
                ignoreTables("a")
            }
        val expected = listOf("ignoreTables \"a\"", "ignoreColumns \"items.b\"", "ignoreColumnTypes \"items.c\"")
        assertEquals(expected, expected.sortedBy { all.indexOf(it) }, all)
        assertTrue(expected.all { it in all }, all)
    }

    @Test
    fun `ignoreColumnTypes has no effect on H2`() {
        val report = check("db/drift-missing-column") { ignoreColumnTypes("items.qty") }
        assertTrue(report.missingColumns.any { it.lowercase().endsWith("items.qty") }, report.toString())
    }

    @Test
    fun `ignoreColumnTypes keeps the statements of a changed column on H2`() {
        val report = check("db/drift-changed-default") { ignoreColumnTypes("items.qty") }
        assertTrue(report.statements.any { it.contains("qty", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `ignoreColumnTypes keeps a changed length on H2`() {
        val report = check("db/drift-changed-size") { ignoreColumnTypes("items.title", "items.price") }
        assertTrue(report.statements.any { it.contains("title", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `the index H2 creates for a foreign key is not reported whatever its suffix`() {
        val withComments = listOf(DriftUsers, DriftComments)
        val report = SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-comments"), withComments)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `the index of a foreign key with a custom name is not reported`() {
        val replies = listOf(DriftUsers, DriftReplies)
        val report = SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-fk-custom"), replies)
        assertTrue(report.isClean, report.toString())
    }

    @Test
    fun `a missing unique constraint is reported unless its column is ignored`() {
        val users = listOf(DriftUsers)
        val report = SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-missing-unique"), users)
        assertTrue(report.statements.any { it.contains("UNIQUE", ignoreCase = true) }, report.toString())
        val ignored =
            SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-missing-unique"), users) {
                ignoreColumns("users.email")
            }
        assertTrue(ignored.isClean, ignored.toString())
    }

    @Test
    fun `a column named name is real drift on H2 because Exposed quotes it in lower case`() {
        val notes = listOf(DriftUsers, DriftNotes)
        val report = SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-name"), notes)
        assertEquals(1, report.missingColumns.size, report.toString())
        assertTrue(report.missingColumns.single().endsWith(".name"), report.toString())
        assertEquals(1, report.unexpectedColumns.size, report.toString())
        assertTrue(report.unexpectedColumns.single().endsWith(".NAME"), report.toString())
        assertEquals(1, report.statements.size, report.toString())
        assertTrue(report.statements.single().contains("ALTER COLUMN \"name\""), report.toString())
        val ignored =
            SchemaDrift.check(DriftSupport.newH2(), DriftSupport.registry("db/drift-name"), notes) {
                ignoreColumns("notes.name")
            }
        assertTrue(ignored.isClean, ignored.toString())
    }

    @Test
    fun `an ignored users id does not hide the missing foreign key of items`() {
        val report = check("db/drift-missing-fk") { ignoreColumns("users.id") }
        assertTrue(report.statements.any { it.contains("FOREIGN KEY", ignoreCase = true) }, report.toString())
    }

    @Test
    fun `check refuses to run inside a transaction`() {
        val database = DriftSupport.newH2()
        transaction(database) {
            val error =
                assertFailsWith<IllegalStateException> {
                    SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables)
                }
            assertTrue(error.message.orEmpty().contains("inside a transaction"), error.message)
        }
        assertTrue(transaction(database) { SchemaUtils.listTables() }.isEmpty())
    }

    @Test
    fun `a history table that the runner would refuse is refused`() {
        val database = DriftSupport.newH2()
        listOf("MY_HISTORY", "public.a.history", "", " ", "1history", "a-b", "a".repeat(49)).forEach { name ->
            assertFailsWith<IllegalArgumentException>(name) { SchemaDrift.compare(database, tables) { historyTable = name } }
            assertFailsWith<IllegalArgumentException>(name) {
                SchemaDrift.check(database, DriftSupport.registry("db/drift-match"), tables) { historyTable = name }
            }
        }
        SchemaDrift.compare(database, tables) { historyTable = "a".repeat(48) }
    }

    @Test
    fun `a schema in an ignored table is refused and in an ignored column matches nothing`() {
        val database = DriftSupport.newH2()

        fun refused(configure: SchemaDriftOptions.() -> Unit): String =
            assertFailsWith<IllegalArgumentException> { SchemaDrift.compare(database, tables, configure) }.message.orEmpty()

        assertTrue(refused { ignoreTables("public.items") }.contains("must not have a schema"))
        assertTrue(refused { ignoreColumns("public.items.qty") }.contains("match nothing"))
        assertTrue(refused { ignoreColumnTypes("public.items.qty") }.contains("match nothing"))
    }

    @Test
    fun `a quoted table name with a dot is accepted by the options and an unquoted one is refused`() {
        val database = DriftSupport.newH2()
        transaction(database) { SchemaUtils.create(DriftDottedName) }
        val dotted = listOf(DriftDottedName)

        SchemaDrift.compare(database, dotted) { ignoreTables("\"my.table\"") }.assertNoDrift()
        SchemaDrift.compare(database, dotted) { ignoreColumns("\"my.table\".note") }.assertNoDrift()
        SchemaDrift.compare(database, dotted) { ignoreColumnTypes("\"my.table\".note") }.assertNoDrift()
        val refused = assertFailsWith<IllegalArgumentException> { SchemaDrift.compare(database, dotted) { ignoreTables("my.table") } }
        assertTrue(refused.message.orEmpty().contains("must not have a schema"))
        assertFailsWith<IllegalArgumentException> { SchemaDrift.compare(database, dotted) { ignoreColumns("\"my.table\"") } }
    }

    @Test
    fun `with case insensitive identifiers a column in another case is no drift`() {
        val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"
        val database = Database.connect(url, driver = "org.h2.Driver")
        transaction(database) { exec("CREATE TABLE cased_items (id INTEGER PRIMARY KEY, \"firstName\" VARCHAR(50) NOT NULL)") }
        SchemaDrift.compare(database, listOf(DriftCased)).assertNoDrift()
    }

    @Test
    fun `with case insensitive identifiers a table under another case is not taken for an empty one`() {
        val table =
            object : Table("Items") {
                val id = integer("id")
            }
        val url = "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"
        val database = Database.connect(url, driver = "org.h2.Driver")
        transaction(database) { exec("CREATE TABLE \"ITEMS\" (id INTEGER PRIMARY KEY)") }
        val outcome = runCatching { SchemaDrift.compare(database, listOf(table)) }
        val message = outcome.exceptionOrNull()?.message.orEmpty()
        assertTrue(outcome.isFailure && message.contains("no table that matches"), "outcome: $outcome")
    }

    @Test
    fun `a mixed case table declared unquoted is named as declared in the error`() {
        val table =
            object : Table("Items") {
                val id = integer("id")
            }
        val database = DriftSupport.newH2()
        transaction(database) { exec("CREATE TABLE \"Items\" (id INTEGER PRIMARY KEY)") }
        val message = assertFailsWith<IllegalStateException> { SchemaDrift.compare(database, listOf(table)) }.message.orEmpty()
        assertTrue(message.contains("\"Items\""), message)
    }

    @Test
    fun `the options builder cannot be used after the call`() {
        var captured: SchemaDriftOptions? = null
        SchemaDrift.compare(DriftSupport.newH2(), emptyList()) { captured = this }
        assertFailsWith<IllegalStateException> { captured?.ignoreTables("x") }
        assertFailsWith<IllegalStateException> { captured?.ignoreColumnTypes("items.qty") }
    }
}
