package io.github.mrlarkyy.exposedshift.testing

private const val DEFAULT_HISTORY_TABLE = "schema_history"
private val LEADING_PART = Regex("^$NAME_PART")
private val HISTORY_TABLE_NAME = Regex("(?:[a-z_][a-z0-9_]{0,62}\\.)?([a-z_][a-z0-9_]{0,47})")

/**
 * Configures a [SchemaDrift] call. The builder is only valid inside the block it is passed to; any use after that
 * ended throws [IllegalStateException]. Names match case-insensitively. It is not thread-safe.
 *
 * An entry of [ignoreTables], [ignoreColumns] or [ignoreColumnTypes] that matches nothing (a misspelt, renamed or
 * dropped name) makes [SchemaDrift.check] and [SchemaDrift.compare] throw [IllegalArgumentException] naming every such
 * entry, because it would hide nothing.
 *
 * ```
 * SchemaDrift.compare(database, listOf(Items)) {
 *     ignoreTables("flyway_leftover")
 *     ignoreColumns("items.legacy_note")
 *     ignoreColumnTypes("items.payload")
 * }
 * ```
 */
public class SchemaDriftOptions internal constructor() {
    private var closed = false
    private val tables = LinkedHashSet<String>()
    private val columns = LinkedHashSet<Pair<String, String>>()
    private val columnTypes = LinkedHashSet<Pair<String, String>>()

    /**
     * The name of the history table of the runner, never reported as unexpected; neither is its H2 lock table
     * `<historyTable>_lock`, unless an Exposed table declares that name. Use the same value as in
     * `Shift.configure`; it must follow the same rule, a table of 1 to 48 characters of `[a-z_][a-z0-9_]*`, optionally
     * preceded by a schema of 1 to 63 such characters and a dot (`audit.schema_history`). The tables are matched by
     * the table part, without the schema. The default is `schema_history`.
     */
    public var historyTable: String = DEFAULT_HISTORY_TABLE
        set(value) {
            checkOpen()
            field = value
        }

    /**
     * Tables that are neither reported as unexpected nor compared, even if they are declared. Each name must be a
     * declared table or a table of the database. A dot inside double quotes or backticks belongs to the name, so
     * `"my.table"` is the table `my.table`.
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
            require(TableName.parse(name).schema == null) {
                "ignoreTables: a table name must not have a schema, got ${name.quotedForMessage()}"
            }
            tables.add(identifierKey(name))
        }
    }

    /**
     * Columns that are neither reported as missing or unexpected nor reflected in the statements, each written as
     * `table.column`. The statements left out are the changes of the column (`ALTER TABLE ... ADD/DROP/ALTER/MODIFY`)
     * and the indexes that contain it; foreign keys that reference it are still reported. Each entry must be a declared
     * column, or a column the database has in a compared table.
     *
     * ```
     * ignoreColumns("items.legacy_note")
     * ```
     *
     * @throws IllegalArgumentException if a specification is not `table.column` with both parts not blank. The table
     * is the text before the first dot outside double quotes and backticks, so the table `my.table` is written
     * `"my.table".note`, and a column whose name has a dot is written `table.x.b`.
     */
    public fun ignoreColumns(vararg specs: String) {
        checkOpen()
        for (spec in specs) {
            columns.add(columnKey("ignoreColumns", spec))
        }
    }

    /**
     * Columns whose changed type is not reported, each written as `table.column`. On SQLite, where the check
     * compares the declared type with the live one by affinity; it hides the `Changed column types` line of the
     * column, including the line of an auto increment column that is not an `INTEGER PRIMARY KEY` rowid alias (which
     * can hide a key that generates no id). The changed default and nullability, and a missing or unexpected column,
     * are still reported. On PostgreSQL it removes the `ALTER COLUMN c TYPE ...` part from the statement of the column,
     * keeps the rest, and drops a statement that has nothing left; Exposed 1.0.x writes that part for any change of the
     * column, so a changed default may then show as the remaining part only. It has no effect on MySQL, MariaDB and H2,
     * where Exposed restates the whole column in one statement; use [ignoreColumns] there.
     * [ignoreColumns] on the same column hides everything and wins. Each entry must be a declared column.
     *
     * ```
     * ignoreColumnTypes("items.payload")
     * ```
     *
     * @throws IllegalArgumentException if a specification is not `table.column` with both parts not blank. The table
     * is the text before the first dot outside double quotes and backticks.
     */
    public fun ignoreColumnTypes(vararg specs: String) {
        checkOpen()
        for (spec in specs) {
            columnTypes.add(columnKey("ignoreColumnTypes", spec))
        }
    }

    private fun columnKey(
        option: String,
        spec: String,
    ): Pair<String, String> {
        val leading = LEADING_PART.find(spec)
        val table = leading?.value ?: spec.substringBefore('.')
        val rest = spec.substring(leading?.range?.last?.plus(1) ?: table.length)
        val column = if (rest.startsWith('.')) rest.substring(1) else ""
        require(table.isNotBlank() && column.isNotBlank()) {
            "$option: expected \"table.column\" with both parts not blank and no schema, " +
                "got ${spec.quotedForMessage()}"
        }
        return identifierKey(table) to columnKey(column)
    }

    internal fun seal(): SchemaDriftConfig {
        checkOpen()
        closed = true
        val match = HISTORY_TABLE_NAME.matchEntire(historyTable)
        requireNotNull(match) {
            "Invalid historyTable: use 1 to 48 lower-case letters, digits and underscores for the table, not " +
                "starting with a digit, optionally preceded by a schema of 1 to 63 such characters and a dot; the " +
                "same rule as Shift.configure"
        }
        val table = match.groupValues[1]
        return SchemaDriftConfig(
            historyTable = historyTable,
            // The H2 lock table of the runner (H2MigrationLock in the exposed module); keep the suffix in sync.
            lockTable = "${table}_lock",
            ignoredTables = tables + table,
            ignoredTableEntries = tables.toSet(),
            ignoredColumns = columns.toSet(),
            ignoredColumnTypes = columnTypes.toSet(),
        )
    }

    private fun checkOpen() {
        check(!closed) { "The options are already built, their builder cannot be used any more" }
    }
}
