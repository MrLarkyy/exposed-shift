package io.github.mrlarkyy.exposedshift.testing

private const val DEFAULT_HISTORY_TABLE = "schema_history"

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
     * The name of the history table of the runner, never reported as unexpected. Use the same value as in
     * `Shift.configure`. The default is `schema_history`.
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
     * @throws IllegalArgumentException if a name is blank.
     */
    public fun ignoreTables(vararg names: String) {
        checkOpen()
        for (name in names) {
            require(name.isNotBlank()) { "ignoreTables: a table name must not be blank" }
            tables.add(name.lowercase())
        }
    }

    /**
     * Columns that are neither reported as missing or unexpected nor reflected in the statements, each written as
     * `table.column`.
     *
     * ```
     * ignoreColumns("items.legacy_note")
     * ```
     *
     * @throws IllegalArgumentException if a specification is not `table.column` with both parts not blank.
     */
    public fun ignoreColumns(vararg specs: String) {
        checkOpen()
        for (spec in specs) {
            val table = spec.substringBeforeLast('.', "")
            val column = spec.substringAfterLast('.')
            require(table.isNotBlank() && column.isNotBlank() && '.' in spec) {
                "ignoreColumns: expected \"table.column\" with both parts not blank, got ${spec.quotedForMessage()}"
            }
            columns.add(table.lowercase() to column.lowercase())
        }
    }

    internal fun seal(): SchemaDriftConfig {
        checkOpen()
        closed = true
        require(historyTable.isNotBlank()) { "historyTable must not be blank" }
        return SchemaDriftConfig(
            historyTable = historyTable.lowercase(),
            ignoredTables = tables + historyTable.lowercase(),
            ignoredColumns = columns.toSet(),
        )
    }

    private fun checkOpen() {
        check(!closed) { "The options are already built, their builder cannot be used any more" }
    }
}
