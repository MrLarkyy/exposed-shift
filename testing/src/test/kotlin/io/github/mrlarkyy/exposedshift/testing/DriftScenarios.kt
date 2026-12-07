package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Drift scenarios every database must show: a migration set that matches the tables is clean, and a forgotten table,
 * column, unique index or foreign key is reported. A subclass names the databases through [targets]; each scenario
 * runs once per target on a database [DriftTarget.open] returns, so scenarios never see each other's tables.
 *
 * The scenarios read the migration sets `match`, `missing-table`, `missing-column`, `missing-unique`, `missing-fk` and
 * `changed-default` below [DriftTarget.sqlDir]; `match` holds the DDL Exposed generates for [DriftUsers] and
 * [DriftItems] in that dialect.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class DriftScenarios {
    /** The databases the scenarios run on. */
    abstract fun targets(): List<DriftTarget>

    private val tables = DriftSupport.tables

    private fun check(
        target: DriftTarget,
        set: String,
    ): SchemaDriftReport = SchemaDrift.check(target.open(), DriftSupport.registry(target.location(set)), tables)

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `migrations that match the tables are clean`(target: DriftTarget) {
        val report = check(target, "match")
        assertTrue(report.isClean, report.toString())
        report.assertNoDrift()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `comparing the migrated database again is clean`(target: DriftTarget) {
        val database = target.open()
        SchemaDrift.check(database, DriftSupport.registry(target.location("match")), tables).assertNoDrift()
        SchemaDrift.compare(database, tables).assertNoDrift()
        SchemaDrift.compare(database, tables).assertNoDrift()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a table the migrations do not create is named`(target: DriftTarget) {
        val report = check(target, "missing-table")
        assertEquals(1, report.missingTables.size, report.toString())
        assertTrue(report.missingTables.single().equals("items", ignoreCase = true), report.toString())
        assertTrue(report.statements.isNotEmpty(), report.toString())
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("items", ignoreCase = true), error.message)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a column the migrations do not create is named with its table`(target: DriftTarget) {
        val report = check(target, "missing-column")
        assertEquals(listOf("ITEMS.QTY"), report.missingColumns.map { it.uppercase() }, report.toString())
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.statements.any { it.contains("qty", ignoreCase = true) }, report.toString())
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a unique index the migrations do not create is reported`(target: DriftTarget) {
        val report = check(target, "missing-unique")
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(
            report.statements.any { it.contains("users_email_unique", ignoreCase = true) || it.contains("email", ignoreCase = true) },
            report.toString(),
        )
        assertFailsWith<AssertionError> { report.assertNoDrift() }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a foreign key the migrations do not create is reported`(target: DriftTarget) {
        val report = check(target, "missing-fk")
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.statements.any { it.contains("fk_items_user_id__id", ignoreCase = true) }, report.toString())
        assertFailsWith<AssertionError> { report.assertNoDrift() }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a changed column default is reported`(target: DriftTarget) {
        val report = check(target, "changed-default")
        assertTrue(report.missingTables.isEmpty(), report.toString())
        assertTrue(report.missingColumns.isEmpty(), report.toString())
        assertTrue(report.unexpectedColumns.isEmpty(), report.toString())
        assertTrue(report.statements.any { it.contains("qty", ignoreCase = true) }, report.toString())
        val error = assertFailsWith<AssertionError> { report.assertNoDrift() }
        assertTrue(error.message.orEmpty().contains("qty", ignoreCase = true), error.message)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `an ignore entry that matches nothing is refused and one that matches is accepted`(target: DriftTarget) {
        val registry = DriftSupport.registry(target.location("match"))
        val error =
            assertFailsWith<IllegalArgumentException> {
                SchemaDrift.check(target.open(), registry, tables) { ignoreTables("no_such_table") }
            }
        assertTrue(error.message.orEmpty().contains("no_such_table"), error.message)
        SchemaDrift.check(target.open(), registry, tables) {
            ignoreTables("users")
            ignoreColumns("items.qty")
            ignoreColumnTypes("items.qty")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a table and a column only the database has are accepted by their ignore entries`(target: DriftTarget) {
        val database = target.open()
        transaction(database) { exec("CREATE TABLE other_tbl (id INT)") }
        val registry = DriftSupport.registry(target.location("match"))
        SchemaDrift.check(database, registry, tables) { ignoreTables("other_tbl") }.assertNoDrift()
        transaction(database) { exec("ALTER TABLE items ADD COLUMN extra_c INT") }
        val report = SchemaDrift.compare(database, tables) { ignoreTables("other_tbl") }
        assertTrue(report.unexpectedColumns.any { it.contains("extra_c", ignoreCase = true) }, report.toString())
        val ignored =
            SchemaDrift.compare(database, tables) {
                ignoreTables("other_tbl")
                ignoreColumns("items.extra_c")
            }
        ignored.assertNoDrift()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `the history table exists but is not reported and no lock table exists`(target: DriftTarget) {
        val database = target.open()
        val report = SchemaDrift.check(database, DriftSupport.registry(target.location("match")), tables)
        assertTrue(report.isClean, report.toString())
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertTrue(existing.any { it.endsWith("schema_history", ignoreCase = true) }, existing.toString())
        assertFalse(existing.any { it.endsWith("schema_history_lock", ignoreCase = true) }, existing.toString())
        SchemaDrift.compare(database, tables).assertNoDrift()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    fun `a custom history table is not reported`(target: DriftTarget) {
        val database = target.open()
        SchemaDrift.check(database, DriftSupport.registry(target.location("match")), tables) { historyTable = "my_history" }.assertNoDrift()
        val existing = transaction(database) { SchemaUtils.listTables() }
        assertTrue(existing.any { it.endsWith("my_history", ignoreCase = true) }, existing.toString())
        SchemaDrift.compare(database, tables) { historyTable = "my_history" }.assertNoDrift()
    }
}
