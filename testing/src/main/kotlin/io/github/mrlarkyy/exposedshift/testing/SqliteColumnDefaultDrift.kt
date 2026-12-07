package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.AutoIncColumnType
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LiteralOp
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/**
 * Compares the column defaults of SQLite with the declared ones, because `SQLiteDialect` of Exposed does not report a
 * changed default. Both sides go through [SqliteDefaultText], so equal defaults written differently do not count.
 */
internal object SqliteColumnDefaultDrift : ColumnDefaultDrift {
    /** What `PRAGMA table_info` reports for one column. */
    private class LiveColumn(
        val type: String,
        val default: String?,
    )

    private const val TABLE_INFO = "SELECT name, type, dflt_value FROM pragma_table_info(?)"
    private const val TABLE_INFO_IN_SCHEMA = "SELECT name, type, dflt_value FROM pragma_table_info(?, ?)"

    override fun changedDefaults(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
    ): List<String> {
        val lines = ArrayList<String>()
        for (table in tables) {
            val live = liveColumns(table)
            val tableName = identifierKey(table.nameInDatabaseCase())
            for (column in table.columns) {
                val columnName = identifierKey(column.nameInDatabaseCase())
                if ((tableName to columnName) in ignoredColumns || skipped(column)) continue
                val actual = live[columnName] ?: continue
                val declared = declaredDefault(column)
                val matches =
                    SqliteDefaultText
                        .canonical(actual.default)
                        .matches(SqliteDefaultText.canonical(declared), SqliteAffinity.of(actual.type))
                if (!matches) {
                    lines.add(changedDefaultLine("${table.nameInDatabaseCase()}.${column.nameInDatabaseCase()}", actual.default, declared))
                }
            }
        }
        return lines
    }

    /** The report line of a changed default: `"table.column": database "x", tables "y"`, with `none` for no default. */
    fun changedDefaultLine(
        column: String,
        database: String?,
        tables: String?,
    ): String =
        "${column.quotedForMessage()}: database ${database?.quotedForMessage() ?: "none"}, " +
            "tables ${tables?.quotedForMessage() ?: "none"}"

    /** Columns Exposed leaves out of its own default comparison. */
    private fun skipped(column: Column<*>): Boolean = column.isDatabaseGenerated() || column.columnType is AutoIncColumnType<*>

    private fun declaredDefault(column: Column<*>): String? {
        val expression = column.defaultValueInDb() ?: return null
        if (expression is LiteralOp<*> && expression.value == null) return null
        return currentDialect.dataTypeProvider.processForDefaultValue(expression)
    }

    private fun liveColumns(table: Table): Map<String, LiveColumn> {
        val name = table.nameInDatabaseCaseUnquoted().substringAfterLast('.')
        val schema = table.schemaName
        val arguments = listOfNotNull(TextColumnType() to name, schema?.let { TextColumnType() to it })
        val sql = if (schema == null) TABLE_INFO else TABLE_INFO_IN_SCHEMA
        val columns = LinkedHashMap<String, LiveColumn>()
        TransactionManager.current().exec(sql, arguments, StatementType.SELECT) { rows ->
            while (rows.next()) {
                columns.putIfAbsent(rows.getString(1).lowercase(), LiveColumn(rows.getString(2).orEmpty(), rows.getString(3)))
            }
        }
        return columns
    }
}
