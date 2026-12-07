package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

object DriftSupport {
    val tables = listOf(DriftUsers, DriftItems)

    fun newH2(): Database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    fun registry(location: String): MigrationRegistry = MigrationRegistry.build { sql(location) }

    /**
     * Creates [DriftQuoted] in [database] and checks that its quoted columns are compared and ignored by their
     * names without quotes: none is reported missing or unexpected, and no ignore entry is refused as stale.
     */
    fun assertQuotedColumnsMatch(database: Database) {
        transaction(database) { SchemaUtils.create(DriftQuoted) }
        SchemaDrift.compare(database, listOf(DriftQuoted)).assertNoDrift()
        val ignored =
            SchemaDrift.compare(database, listOf(DriftQuoted)) {
                ignoreColumnTypes("quoted_items.title")
                ignoreColumns("quoted_items.my title")
                ignoreColumnTypes("quoted_items.my title")
            }
        ignored.assertNoDrift()
    }

    /**
     * Checks that a mixed-case column, which Exposed writes quoted, matches only its exact live name: the table
     * Exposed creates is clean, and a table whose migration wrote the column unquoted (so the database folded its
     * case) is reported as missing and unexpected, and an ignore entry still hides it.
     */
    fun assertCaseOfQuotedColumnsIsKept(
        exact: Database,
        folded: Database,
    ) {
        transaction(exact) { SchemaUtils.create(DriftCased) }
        SchemaDrift.compare(exact, listOf(DriftCased)).assertNoDrift()

        transaction(folded) { exec("CREATE TABLE cased_items (id INTEGER PRIMARY KEY, firstName VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(folded, listOf(DriftCased))
        assertTrue(report.missingColumns.single().endsWith(".firstName"), report.toString())
        assertTrue(report.unexpectedColumns.single().substringAfterLast('.') in folded(), report.toString())
        val ignored = SchemaDrift.compare(folded, listOf(DriftCased)) { ignoreColumns("cased_items.firstname") }
        assertTrue(ignored.missingColumns.isEmpty() && ignored.unexpectedColumns.isEmpty(), ignored.toString())
    }

    /**
     * Checks that live columns differing only in case stay apart: the exact `"firstName"` that Exposed declares is
     * found and the unquoted `firstname` beside it is reported as unexpected, whichever of the two was added first.
     */
    fun assertCaseVariantsAreNotMerged(
        firstOrder: Database,
        secondOrder: Database,
    ) {
        transaction(firstOrder) {
            exec("CREATE TABLE cased_items (id INTEGER PRIMARY KEY, firstname VARCHAR(50) NOT NULL)")
            exec("ALTER TABLE cased_items ADD COLUMN \"firstName\" VARCHAR(50) NOT NULL")
        }
        transaction(secondOrder) {
            exec("CREATE TABLE cased_items (id INTEGER PRIMARY KEY, \"firstName\" VARCHAR(50) NOT NULL)")
            exec("ALTER TABLE cased_items ADD COLUMN firstname VARCHAR(50) NOT NULL")
        }
        for (database in listOf(firstOrder, secondOrder)) {
            val report = SchemaDrift.compare(database, listOf(DriftCased))
            assertTrue(report.missingColumns.isEmpty(), report.toString())
            assertTrue(report.unexpectedColumns.size == 1, report.toString())
            assertTrue(report.unexpectedColumns.single().substringAfterLast('.') in folded(), report.toString())
        }
    }

    /**
     * Checks that a column Exposed writes unquoted (`firstname`, which the database stores folded) matches only its
     * folded name: a live `"FirstName"` alone is reported as missing and unexpected, and beside the folded twin, in
     * either order, the twin is the declared column and `"FirstName"` is unexpected.
     */
    fun assertUnquotedColumnMatchesOnlyItsFoldedName(
        alone: Database,
        firstOrder: Database,
        secondOrder: Database,
    ) {
        transaction(alone) { exec("CREATE TABLE folded_items (id INTEGER PRIMARY KEY, \"FirstName\" VARCHAR(50) NOT NULL)") }
        val report = SchemaDrift.compare(alone, listOf(DriftFolded))
        assertTrue(report.missingColumns.single().substringAfterLast('.') in folded(), report.toString())
        assertTrue(report.unexpectedColumns.single().endsWith(".FirstName"), report.toString())

        transaction(firstOrder) {
            exec("CREATE TABLE folded_items (id INTEGER PRIMARY KEY, firstname VARCHAR(50) NOT NULL)")
            exec("ALTER TABLE folded_items ADD COLUMN \"FirstName\" VARCHAR(50) NOT NULL")
        }
        transaction(secondOrder) {
            exec("CREATE TABLE folded_items (id INTEGER PRIMARY KEY, \"FirstName\" VARCHAR(50) NOT NULL)")
            exec("ALTER TABLE folded_items ADD COLUMN firstname VARCHAR(50) NOT NULL")
        }
        for (database in listOf(firstOrder, secondOrder)) {
            val twins = SchemaDrift.compare(database, listOf(DriftFolded))
            assertTrue(twins.missingColumns.isEmpty(), twins.toString())
            assertTrue(twins.unexpectedColumns.single().endsWith(".FirstName"), twins.toString())
        }
    }

    /** Checks that a table with no columns, which Exposed cannot read, is reported with every declared column missing. */
    fun assertTableWithoutColumnsIsReported(database: Database) {
        transaction(database) { exec("CREATE TABLE cased_items ()") }
        val report = SchemaDrift.compare(database, listOf(DriftCased))
        assertTrue(report.missingColumns.size == 2, report.toString())
        assertTrue(report.missingColumns.any { it.endsWith(".firstName") }, report.toString())
        assertTrue(report.unexpectedColumns.isEmpty() && report.missingTables.isEmpty(), report.toString())
    }

    /**
     * Checks that a live table whose name differs from the declared `cased_items` only in case ([liveName], quoted so
     * the database keeps it) fails with the error that names the declared table, with columns and without any.
     */
    fun assertTableInAnotherCaseIsNamed(
        withColumns: Database,
        withoutColumns: Database,
        liveName: String,
    ) {
        transaction(withColumns) { exec("CREATE TABLE \"$liveName\" (id INTEGER PRIMARY KEY, \"firstName\" VARCHAR(50) NOT NULL)") }
        transaction(withoutColumns) { exec("CREATE TABLE \"$liveName\" ()") }
        for (database in listOf(withColumns, withoutColumns)) {
            val error = assertFailsWith<IllegalStateException> { SchemaDrift.compare(database, listOf(DriftCased)) }
            val message = error.message.orEmpty()
            assertTrue(message.contains("\"cased_items\"", ignoreCase = true) && message.contains("case"), message)
        }
    }

    /** The folded forms of `firstname`: lower case on PostgreSQL, upper case on H2. */
    private fun folded(): Set<String> = setOf("firstname", "FIRSTNAME")

    /**
     * The same check for [DriftBackticked], whose names are quoted with backticks (MySQL and MariaDB). Exposed itself
     * proposes to add and drop such a column on these databases, so the plain report keeps those statements; the
     * columns are not reported, and ignoring them hides the statements as well.
     */
    fun assertBacktickedColumnsMatch(database: Database) {
        transaction(database) { SchemaUtils.create(DriftBackticked) }
        val plain = SchemaDrift.compare(database, listOf(DriftBackticked))
        assertTrue(plain.missingColumns.isEmpty() && plain.unexpectedColumns.isEmpty(), plain.toString())
        SchemaDrift
            .compare(database, listOf(DriftBackticked)) {
                ignoreColumns("backticked_items.title", "backticked_items.my title")
            }.assertNoDrift()
    }

    /**
     * Checks that a column `"x.b"` is a column of its own beside `b`: both declared and live is no drift, a missing
     * `"x.b"` is reported although `b` exists, and `table.x.b` ignores it.
     */
    fun assertDottedColumnsMatch(database: Database) {
        transaction(database) { SchemaUtils.create(DriftDottedLive) }
        val missing = SchemaDrift.compare(database, listOf(DriftDotted))
        assertTrue(missing.missingColumns.size == 1 && "x.b" in missing.missingColumns.single(), missing.toString())
        assertTrue(missing.unexpectedColumns.isEmpty(), missing.toString())
        SchemaDrift.compare(database, listOf(DriftDotted)) { ignoreColumns("dotted_items.x.b") }.let { report ->
            assertTrue(report.missingColumns.isEmpty() && report.unexpectedColumns.isEmpty(), report.toString())
        }
        transaction(database) { SchemaUtils.drop(DriftDottedLive) }
        transaction(database) { SchemaUtils.create(DriftDotted) }
        SchemaDrift.compare(database, listOf(DriftDotted)).assertNoDrift()
    }
}
