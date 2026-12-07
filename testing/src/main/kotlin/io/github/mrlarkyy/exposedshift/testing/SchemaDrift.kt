package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.H2Dialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils

/**
 * Checks that the migrations of a project build the schema its Exposed tables describe. It is framework-neutral:
 * a difference is reported as [SchemaDriftReport], and [SchemaDriftReport.assertNoDrift] fails with a plain
 * [AssertionError].
 *
 * [check] migrates an empty database through the public runner, exactly as production does, and compares the result.
 * [compare] only compares a database that is already migrated, which also serves databases the runner does not
 * support yet.
 *
 * ```
 * @Test
 * fun `migrations match the tables`() {
 *     val database = Database.connect("jdbc:h2:mem:drift;DB_CLOSE_DELAY=-1")
 *     SchemaDrift.check(database, registry, listOf(Items, Users)).assertNoDrift()
 * }
 * ```
 */
public object SchemaDrift {
    /**
     * Migrates [database] with [registry], then compares it with [tables]. The database must be empty, other than
     * the history table and the tables ignored in [configure]; use a new in-memory or container database for each
     * call.
     *
     * @param configure sets the history table name and the ignore rules; see [SchemaDriftOptions].
     * @return what differs; check it with [SchemaDriftReport.assertNoDrift].
     * @throws IllegalStateException if the database already has tables, or this is called inside a transaction;
     * the message never contains the JDBC URL. The migration errors of the runner are passed on unchanged.
     * @throws IllegalArgumentException if an option is invalid, or an ignore entry matches nothing (see
     * [SchemaDriftOptions]); the entries are checked after the migrations ran.
     */
    @JvmStatic
    public fun check(
        database: Database,
        registry: MigrationRegistry,
        tables: List<Table>,
        configure: SchemaDriftOptions.() -> Unit = {},
    ): SchemaDriftReport {
        check(TransactionManager.currentOrNull() == null) {
            "SchemaDrift.check must not be called inside a transaction: the migrations run their own"
        }
        val config = seal(configure)
        val foreign = transaction(database) { liveTables().filter { liveOnly(it, config) } }
        check(foreign.isEmpty()) {
            "The drift check needs an empty database, but found ${foreign.size} table(s) that are not ignored; " +
                "use a new database for each check"
        }
        Shift.configure(database, registry) { historyTable = config.historyTable }.migrate()
        return compare(database, tables, config)
    }

    /**
     * Compares [database] with [tables] without changing it: missing and unexpected tables and columns, and the
     * statements Exposed would need to make it match. On SQLite it also compares the column defaults, NOT NULL and
     * type affinity, which Exposed does not report there. The history table and the ignored tables and columns are left out.
     *
     * ```
     * val report = SchemaDrift.compare(database, listOf(Items)) { ignoreTables("flyway_leftover") }
     * ```
     *
     * @param configure sets the history table name and the ignore rules; see [SchemaDriftOptions].
     * @throws IllegalArgumentException if an option is invalid, or an ignore entry matches nothing (see
     * [SchemaDriftOptions]).
     */
    @JvmStatic
    public fun compare(
        database: Database,
        tables: List<Table>,
        configure: SchemaDriftOptions.() -> Unit = {},
    ): SchemaDriftReport = compare(database, tables, seal(configure))

    private fun seal(configure: SchemaDriftOptions.() -> Unit): SchemaDriftConfig {
        val options = SchemaDriftOptions()
        options.configure()
        return options.seal()
    }

    private fun compare(
        database: Database,
        tables: List<Table>,
        config: SchemaDriftConfig,
    ): SchemaDriftReport {
        val declared = tables.filter { key(it.nameInDatabaseCase()) !in config.ignoredTables }
        return transaction(database) {
            val existing = liveTables()
            val existingKeys = existing.mapTo(HashSet()) { key(it) }
            val (present, absent) = declared.partition { key(it.nameInDatabaseCase()) in existingKeys }
            val declaredKeys = declared.mapTo(HashSet()) { key(it.nameInDatabaseCase()) }

            val missingColumns = ArrayList<String>()
            val unexpectedColumns = ArrayList<String>()
            val actualColumns = liveColumns(present, existing)
            for (table in present) {
                val tableName = key(table.nameInDatabaseCase())
                val expected = table.columns.groupBy { columnKey(it.nameInDatabaseCase()) }
                val actual = actualColumns[table].orEmpty().groupBy { columnKey(it) }
                for ((name, columns) in expected) {
                    if ((tableName to name) in config.ignoredColumns) continue
                    val live = actual[name].orEmpty()
                    for (column in columns) {
                        if (live.none { matchesLive(column, it) }) {
                            missingColumns.add("${table.nameInDatabaseCase()}.${column.nameInDatabaseCase()}")
                        }
                    }
                }
                for ((name, live) in actual) {
                    if ((tableName to name) in config.ignoredColumns) continue
                    val columns = expected[name].orEmpty()
                    for (original in live) {
                        if (columns.none { matchesLive(it, original) }) {
                            unexpectedColumns.add("${table.nameInDatabaseCase()}.$original")
                        }
                    }
                }
            }

            val declaredColumns = HashMap<String, MutableSet<String>>()
            for (table in tables) {
                val names = declaredColumns.getOrPut(key(table.nameInDatabaseCase())) { HashSet() }
                table.columns.mapTo(names) { columnKey(it.nameInDatabaseCase()) }
            }
            val liveColumns = HashMap<String, Set<String>>()
            for (table in present) {
                liveColumns[key(table.nameInDatabaseCase())] = actualColumns[table].orEmpty().mapTo(HashSet()) { columnKey(it) }
            }
            val unmatched = UnmatchedIgnores.find(config, declaredColumns, existingKeys, liveColumns)
            require(unmatched.isEmpty()) { UnmatchedIgnores.message(unmatched) }

            val emptyTables = present.filterTo(HashSet()) { actualColumns[it].isNullOrEmpty() }
            val columnDrift = ColumnDrift.forDialect(currentDialect)
            // Exposed cannot read a table without columns, so its statements and column changes are left out; every
            // declared column of it is already reported as missing.
            val readable = declared.filterNot { it in emptyTables }
            val readablePresent = present.filterNot { it in emptyTables }
            val columnChanges = columnDrift.changes(readablePresent, config.ignoredColumns, config.ignoredColumnTypes)

            val foreignKeyNames = declared.flatMapTo(HashSet()) { table -> table.foreignKeys.map { identifierKey(it.fkName) } }
            val filter = DriftStatementFilter(config.ignoredColumns, foreignKeyNames)
            val statements =
                if (readable.isEmpty()) {
                    emptyList()
                } else {
                    MigrationUtils
                        .statementsRequiredForDatabaseMigration(*readable.toTypedArray(), withLogs = false)
                        .filterNot(filter::isNoise)
                        .mapNotNull { columnDrift.withoutIgnoredTypes(it, config.ignoredColumnTypes) }
                }
            SchemaDriftReport(
                missingTables = absent.map { it.nameInDatabaseCase() },
                missingColumns = missingColumns,
                unexpectedTables = existing.filter { key(it) !in declaredKeys && liveOnly(it, config) },
                unexpectedColumns = unexpectedColumns,
                statements = statements,
                changedDefaults = columnChanges.defaults,
                changedTypes = columnChanges.types,
                changedNullability = columnChanges.nullability,
            )
        }
    }

    /**
     * The live columns of [present]. Exposed fails without a message when it finds no live table for a declared one
     * (a schema other than the live one, or a name in another case on a case-sensitive server); then each table is
     * read alone so the error names it. Must run inside a transaction.
     */
    private fun liveColumns(
        present: List<Table>,
        existing: List<String>,
    ): Map<Table, List<String>> =
        try {
            currentDialectMetadata.tableColumns(*present.toTypedArray()).mapValues { (_, columns) -> columns.map { it.name } }
        } catch (failure: IllegalStateException) {
            val metadata = currentDialectMetadata
            val read = HashMap<Table, List<String>>()
            val unreadable = ArrayList<Table>()
            for (table in present) {
                try {
                    read[table] = metadata.tableColumns(table)[table].orEmpty().map { it.name }
                } catch (single: IllegalStateException) {
                    failure.addSuppressed(single)
                    // Exposed fails the same way for a table that exists with no columns: that one has none live.
                    if (existsExactly(table, existing)) read[table] = emptyList() else unreadable.add(table)
                }
            }
            if (read.size == present.size) {
                if (failure.suppressed.isEmpty()) throw failure
                read
            } else {
                val names = unreadable.joinToString { "\"${it.nameInDatabaseCase()}\"" }
                throw IllegalStateException(
                    "The database has no table that matches the declared table(s) $names; check the schema and the " +
                        "case of the name",
                    failure,
                )
            }
        }

    /** Whether [table] is listed in [existing] under its exact name, with or without the schema prefix. */
    private fun existsExactly(
        table: Table,
        existing: List<String>,
    ): Boolean {
        val name = table.nameInDatabaseCase()
        return existing.any { it == name || it.endsWith(".$name") }
    }

    /**
     * Whether the declared [column] and the live column name [live] are the same column. Names match without regard
     * to case, except on PostgreSQL and H2 for a column Exposed writes quoted: the database keeps such a name as
     * written, so a live name in another case is a column every query of Exposed would fail on. Must run inside a
     * transaction.
     */
    private fun matchesLive(
        column: Column<*>?,
        live: String?,
    ): Boolean {
        if (column == null || live == null) return false
        val dialect = currentDialect
        if (dialect !is PostgreSQLDialect && dialect !is H2Dialect) return true
        val identity = TransactionManager.current().identity(column)
        if (identity.length < 2 || !identity.startsWith('"') || !identity.endsWith('"')) return true
        return identity.substring(1, identity.length - 1).replace("\"\"", "\"") == live
    }

    /**
     * The tables of the database now. Exposed caches table names per [Database], and DDL run as SQL text or through
     * another [Database] object does not reach that cache, so it is cleared first; the comparison after this reads
     * the same fresh state. Must run inside a transaction.
     */
    private fun liveTables(): List<String> {
        currentDialectMetadata.resetCaches()
        return SchemaUtils.listTables()
    }

    /** Whether a live table counts as foreign: not ignored and not the lock table of the runner. */
    private fun liveOnly(
        name: String,
        config: SchemaDriftConfig,
    ): Boolean = key(name) !in config.ignoredTables && key(name) != config.lockTable

    private fun key(name: String): String = identifierKey(name)
}
