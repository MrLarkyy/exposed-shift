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
import java.sql.Connection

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
            val actualColumns = liveColumns(present)
            for (table in present) {
                val tableName = key(table.nameInDatabaseCase())
                val expected = table.columns.groupBy { columnKey(it.nameInDatabaseCase()) }
                val actual = actualColumns[table].orEmpty().groupBy { columnKey(it) }
                val exactNames = table.columns.associateWith { exactName(it) }
                for ((name, columns) in expected) {
                    if ((tableName to name) in config.ignoredColumns) continue
                    val live = actual[name].orEmpty()
                    for (column in columns) {
                        val exact = exactNames[column]
                        if (live.none { exact == null || it == exact }) {
                            missingColumns.add("${table.nameInDatabaseCase()}.${exact ?: column.nameInDatabaseCase()}")
                        }
                    }
                }
                for ((name, live) in actual) {
                    if ((tableName to name) in config.ignoredColumns) continue
                    val exacts = expected[name].orEmpty().map { exactNames[it] }
                    for (original in live) {
                        if (exacts.none { it == null || it == original }) {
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
    private fun liveColumns(present: List<Table>): Map<Table, List<String>> =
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
                    if (existsExactly(table)) read[table] = emptyList() else unreadable.add(table)
                }
            }
            if (read.size == present.size) {
                if (failure.suppressed.isEmpty()) throw failure
                read
            } else {
                val names = unreadable.joinToString { "\"${it.tableName}\"" }
                throw IllegalStateException(
                    "The database has no table that matches the declared table(s) $names; check the schema and the " +
                        "case of the name",
                    failure,
                )
            }
        }

    /**
     * Whether the database has [table] under the exact schema and name Exposed reads it with, in the case the
     * database stores. [SchemaUtils.listTables] folds the case of the names, so it cannot tell a table in another
     * case from this one. Only PostgreSQL and H2 allow a table without columns; elsewhere this is false. Must run
     * inside a transaction.
     */
    private fun existsExactly(table: Table): Boolean {
        val dialect = currentDialect
        if (dialect !is PostgreSQLDialect && dialect !is H2Dialect) return false
        val transaction = TransactionManager.current()
        val connection = transaction.connection.connection as? Connection ?: return false
        val schema = transaction.db.identifierManager.inProperCase(table.schemaName ?: connection.schema.orEmpty())
        val name = table.nameInDatabaseCaseUnquoted()
        val metadata = connection.metaData
        // H2 with CASE_INSENSITIVE_IDENTIFIERS resolves the name in any case, so the pattern and rows ignore it.
        val ignoreCase = !metadata.supportsMixedCaseQuotedIdentifiers()
        val escape = metadata.searchStringEscape.orEmpty()
        val schemaPattern = schema.takeIf { it.isNotEmpty() }?.let { likeLiteral(it, escape) }
        val namePattern = if (ignoreCase) "%" else likeLiteral(name, escape)
        metadata.getTables(connection.catalog, schemaPattern, namePattern, null).use { rows ->
            while (rows.next()) {
                if (rows.getString("TABLE_NAME").equals(name, ignoreCase = ignoreCase)) return true
            }
        }
        return false
    }

    /**
     * Whether the database is PostgreSQL or H2 and keeps the case of a quoted name, so a name in another case is a
     * different one. H2 with `CASE_INSENSITIVE_IDENTIFIERS=TRUE` reports that it does not. Must run inside a
     * transaction.
     */
    private fun keepsCaseOfQuotedNames(): Boolean {
        val dialect = currentDialect
        if (dialect !is PostgreSQLDialect && dialect !is H2Dialect) return false
        val connection = TransactionManager.current().connection.connection as? Connection ?: return false
        return connection.metaData.supportsMixedCaseQuotedIdentifiers()
    }

    /** [text] as a JDBC metadata pattern that matches only itself; the rows are compared exactly afterwards anyway. */
    private fun likeLiteral(
        text: String,
        escape: String,
    ): String =
        if (escape.isEmpty()) {
            text
        } else {
            text.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
        }

    /**
     * The name the database stores for the declared [column] on PostgreSQL and H2, which keep the case of a name:
     * the identifier Exposed writes into its SQL, without quotes. A live column matches only under exactly this name;
     * in any other case every query of Exposed on it fails. Null on MySQL, MariaDB and SQLite, which compare column
     * names without regard to case, and on H2 opened with `CASE_INSENSITIVE_IDENTIFIERS=TRUE`, which resolves every
     * name in any case. Must run inside a transaction.
     */
    private fun exactName(column: Column<*>): String? {
        if (!keepsCaseOfQuotedNames()) return null
        val identity = TransactionManager.current().identity(column)
        if (identity.length < 2 || !identity.startsWith('"') || !identity.endsWith('"')) return identity
        return identity.substring(1, identity.length - 1).replace("\"\"", "\"")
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
