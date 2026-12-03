package io.github.mrlarkyy.exposedshift.testing

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils

private val NON_WORD = Regex("\\W+")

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
     * @throws IllegalArgumentException if an option is invalid.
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
        val foreign = transaction(database) { SchemaUtils.listTables().filter { key(it) !in config.ignoredTables } }
        check(foreign.isEmpty()) {
            "The drift check needs an empty database, but found ${foreign.size} table(s) that are not ignored; " +
                "use a new database for each check"
        }
        Shift.configure(database, registry) { historyTable = config.historyTable }.migrate()
        return compare(database, tables, config)
    }

    /**
     * Compares [database] with [tables] without changing it: missing and unexpected tables and columns, and the
     * statements Exposed would need to make it match. The history table and the ignored tables and columns are left
     * out.
     *
     * ```
     * val report = SchemaDrift.compare(database, listOf(Items)) { ignoreTables("flyway_leftover") }
     * ```
     *
     * @param configure sets the history table name and the ignore rules; see [SchemaDriftOptions].
     * @throws IllegalArgumentException if an option is invalid.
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
            val existing = SchemaUtils.listTables()
            val existingKeys = existing.mapTo(HashSet()) { key(it) }
            val (present, absent) = declared.partition { key(it.nameInDatabaseCase()) in existingKeys }
            val declaredKeys = declared.mapTo(HashSet()) { key(it.nameInDatabaseCase()) }

            val missingColumns = ArrayList<String>()
            val unexpectedColumns = ArrayList<String>()
            val actualColumns = currentDialectMetadata.tableColumns(*present.toTypedArray())
            for (table in present) {
                val tableName = key(table.nameInDatabaseCase())
                val expected = table.columns.associateBy { it.nameInDatabaseCase().lowercase() }
                val actual = actualColumns[table].orEmpty().map { it.name }.associateBy { it.lowercase() }
                for ((name, column) in expected) {
                    if ((tableName to name) !in config.ignoredColumns && name !in actual) {
                        missingColumns.add("${table.nameInDatabaseCase()}.${column.nameInDatabaseCase()}")
                    }
                }
                for ((name, original) in actual) {
                    if ((tableName to name) !in config.ignoredColumns && name !in expected) {
                        unexpectedColumns.add("${table.nameInDatabaseCase()}.$original")
                    }
                }
            }

            val foreignKeyNames = declared.flatMapTo(HashSet()) { table -> table.foreignKeys.map { it.fkName.lowercase() } }
            val statements =
                if (declared.isEmpty()) {
                    emptyList()
                } else {
                    MigrationUtils
                        .statementsRequiredForDatabaseMigration(*declared.toTypedArray(), withLogs = false)
                        .filterNot { ignoredByColumn(it, config) || dropsForeignKeyIndex(it, foreignKeyNames) }
                }
            SchemaDriftReport(
                missingTables = absent.map { it.nameInDatabaseCase() },
                missingColumns = missingColumns,
                unexpectedTables = existing.filter { key(it) !in declaredKeys && key(it) !in config.ignoredTables },
                unexpectedColumns = unexpectedColumns,
                statements = statements,
            )
        }
    }

    private fun ignoredByColumn(
        statement: String,
        config: SchemaDriftConfig,
    ): Boolean {
        if (config.ignoredColumns.isEmpty()) return false
        val lower = statement.lowercase()
        if (!lower.startsWith("alter table")) return false
        val tokens = lower.split(NON_WORD).toSet()
        return config.ignoredColumns.any { (table, column) -> table in tokens && column in tokens }
    }

    /**
     * Databases such as H2 create an index for each foreign key, named after the constraint, which Exposed then
     * reports as an index to drop even on a schema it created itself.
     */
    private fun dropsForeignKeyIndex(
        statement: String,
        foreignKeyNames: Set<String>,
    ): Boolean {
        val lower = statement.lowercase().trim()
        if (!lower.startsWith("drop index")) return false
        val index = lower.substringAfterLast(' ').trim('"', '`')
        return index in foreignKeyNames ||
            foreignKeyNames.any { index.startsWith("${it}_index_") && index.drop(it.length + "_index_".length).all(Char::isDigit) }
    }

    private fun key(name: String): String = name.substringAfterLast('.').lowercase()
}
