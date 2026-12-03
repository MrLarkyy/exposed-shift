package io.github.mrlarkyy.exposedshift.testing

private const val DEFAULT_HISTORY_TABLE = "schema_history"
private val HISTORY_TABLE_NAME = Regex("[a-z_][a-z0-9_]{0,47}")

/**
 * Configures a [SchemaDrift] call. The builder is only valid inside the block it is passed to; any use after that
 * ended throws [IllegalStateException]. Names match case-insensitively. It is not thread-safe.
 *
 * ```
 * SchemaDrift.compare(database, listOf(Items)) {
 *     ignoreTables("flyway_leftover")
 *     ignoreColumns("items.legacy_note")
 * }
 * ```
 */
public class SchemaDriftOptions internal constructor() {
    private var closed = false
    private val tables = LinkedHashSet<String>()
    private val columns = LinkedHashSet<Pair<String, String>>()

    /**
     * The name of the history table of the runner, never reported as unexpected; neither is its H2 lock table
     * `<historyTable>_lock`, unless an Exposed table declares that name. Use the same value as in
     * `Shift.configure`; it must follow the same rule, 1 to 48 characters of `[a-z_][a-z0-9_]*`, without a schema.
     * The default is `schema_history`.
     */
    public var historyTable: String = DEFAULT_HISTORY_TABLE
        set(value) {
            checkOpen()
            field = value
        }

    /**
     * Tables that are neither reported as unexpected nor compared, even if they are declared.
     *
     * ```
     * ignoreTables("audit_log", "legacy_import")
     * ```
     *
     * @throws IllegalArgumentException if a name is blank or has a schema (`schema.table`); names are matched without
     * a schema.
     */
    public fun ignoreTables(vararg names: String) {
        checkOpen()
        for (name in names) {
            require(name.isNotBlank()) { "ignoreTables: a table name must not be blank" }
            require('.' !in name) {
                "ignoreTables: a table name must not have a schema, got ${name.quotedForMessage()}"
            }
            tables.add(name.lowercase())
        }
    }

    /**
     * Columns that are neither reported as missing or unexpected nor reflected in the statements, each written as
     * `table.column`. The statements left out are the changes of the column (`ALTER TABLE ... ADD/DROP/ALTER/MODIFY`)
     * and the indexes that contain it; foreign keys that reference it are still reported.
     *
     * ```
     * ignoreColumns("items.legacy_note")
     * ```
     *
     * @throws IllegalArgumentException if a specification is not `table.column` with both parts not blank, or the
     * table has a schema.
     */
    public fun ignoreColumns(vararg specs: String) {
        checkOpen()
        for (spec in specs) {
            val table = spec.substringBeforeLast('.', "")
            val column = spec.substringAfterLast('.')
            require(table.isNotBlank() && column.isNotBlank() && '.' !in table) {
                "ignoreColumns: expected \"table.column\" with both parts not blank and no schema, " +
                    "got ${spec.quotedForMessage()}"
            }
            columns.add(table.lowercase() to column.lowercase())
        }
    }

    internal fun seal(): SchemaDriftConfig {
        checkOpen()
        closed = true
        require(HISTORY_TABLE_NAME.matches(historyTable)) {
            "Invalid historyTable ${historyTable.quotedForMessage()}: use 1 to 48 lower-case letters, digits and " +
                "underscores, not starting with a digit, without a schema; the same rule as Shift.configure"
        }
        return SchemaDriftConfig(
            historyTable = historyTable,
            // The H2 lock table of the runner (H2MigrationLock in the exposed module); keep the suffix in sync.
            lockTable = "${historyTable}_lock".lowercase(),
            ignoredTables = tables + historyTable,
            ignoredColumns = columns.toSet(),
        )
    }

    private fun checkOpen() {
        check(!closed) { "The options are already built, their builder cannot be used any more" }
    }
}
