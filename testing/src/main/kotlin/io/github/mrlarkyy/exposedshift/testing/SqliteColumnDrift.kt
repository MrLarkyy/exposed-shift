package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LiteralOp
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.core.vendors.currentDialect
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/**
 * Compares defaults, type affinity and NOT NULL of SQLite with the declared ones, because `SQLiteDialect` of Exposed
 * reports none of them. Defaults go through [SqliteDefaultText] on both sides, so equal defaults written differently
 * do not count; types are compared by [SqliteAffinity], so lengths and same-affinity spellings do not count.
 */
internal object SqliteColumnDrift : ColumnDrift {
    /** What `PRAGMA table_info` reports for one column. */
    private class LiveColumn(
        val type: String,
        val default: String?,
        val notNull: Boolean,
        val pk: Int,
    )

    private const val TABLE_INFO = "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info(?)"
    private const val TABLE_INFO_IN_SCHEMA = "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info(?, ?)"

    override fun changes(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
    ): ColumnDrift.Changes {
        val defaults = ArrayList<String>()
        val types = ArrayList<String>()
        val nullability = ArrayList<String>()
        for (table in tables) {
            val live = liveColumns(table)
            val tableName = identifierKey(table.nameInDatabaseCase())
            for (column in table.columns) {
                val columnName = identifierKey(column.nameInDatabaseCase())
                if ((tableName to columnName) in ignoredColumns) continue
                val actual = live[columnName] ?: continue
                val label = "${table.nameInDatabaseCase()}.${column.nameInDatabaseCase()}"
                defaultLine(label, column, actual)?.let(defaults::add)
                typeLine(label, column, actual)?.let(types::add)
                nullabilityLine(label, column, actual)?.let(nullability::add)
            }
        }
        return ColumnDrift.Changes(defaults, types, nullability)
    }

    /** The report line of a changed default: `"table.column": database "x", tables "y"`, with `none` for no default. */
    fun changedDefaultLine(
        column: String,
        database: String?,
        tables: String?,
    ): String =
        "${column.quotedForMessage()}: database ${database?.quotedForMessage() ?: "none"}, " +
            "tables ${tables?.quotedForMessage() ?: "none"}"

    /** The report line of a changed type: `"table.column": database "x" (TEXT affinity), tables "y" (INTEGER affinity)`. */
    fun changedTypeLine(
        column: String,
        database: String,
        tables: String,
    ): String =
        "${column.quotedForMessage()}: database ${database.quotedForMessage()} (${SqliteAffinity.of(database)} affinity), " +
            "tables ${tables.quotedForMessage()} (${SqliteAffinity.of(tables)} affinity)"

    /** The report line of a changed nullability: `"table.column": database NULL, tables NOT NULL`. */
    fun changedNullabilityLine(
        column: String,
        databaseNotNull: Boolean,
        tablesNotNull: Boolean,
    ): String = "${column.quotedForMessage()}: database ${nullText(databaseNotNull)}, tables ${nullText(tablesNotNull)}"

    private fun nullText(notNull: Boolean): String = if (notNull) "NOT NULL" else "NULL"

    private fun defaultLine(
        label: String,
        column: Column<*>,
        actual: LiveColumn,
    ): String? {
        if (column.isDatabaseGenerated()) return null
        val declared = declaredDefault(column)
        val matches =
            SqliteDefaultText
                .canonical(actual.default)
                .matches(SqliteDefaultText.canonical(declared), SqliteAffinity.of(actual.type))
        return if (matches) null else changedDefaultLine(label, actual.default, declared)
    }

    private fun typeLine(
        label: String,
        column: Column<*>,
        actual: LiveColumn,
    ): String? {
        val declared = declaredType(column)
        return if (SqliteAffinity.of(actual.type) == SqliteAffinity.of(declared)) null else changedTypeLine(label, actual.type, declared)
    }

    private fun nullabilityLine(
        label: String,
        column: Column<*>,
        actual: LiveColumn,
    ): String? {
        val declaredNotNull = declaredNotNull(column)
        return if (actual.notNull == declaredNotNull) null else changedNullabilityLine(label, actual.notNull, declaredNotNull)
    }

    private fun declaredDefault(column: Column<*>): String? {
        val expression = column.defaultValueInDb() ?: return null
        if (expression is LiteralOp<*> && expression.value == null) return null
        return currentDialect.dataTypeProvider.processForDefaultValue(expression)
    }

    /** The type as Exposed writes it into `CREATE TABLE`, cut before `PRIMARY KEY` like `Column.descriptionDdl` does. */
    private fun declaredType(column: Column<*>): String {
        val sql = column.columnType.sqlType()
        return sql.substringBefore("PRIMARY KEY").trim()
    }

    /** Whether Exposed creates the column NOT NULL: not nullable, and not left NULL because SQLite refuses its default. */
    private fun declaredNotNull(column: Column<*>): Boolean {
        val default = column.defaultValueInDb()
        val leftNull = default != null && column.defaultValueFun == null && !currentDialect.isAllowedAsColumnDefault(default)
        return !(column.columnType.nullable || leftNull)
    }

    private fun liveColumns(table: Table): Map<String, LiveColumn> {
        val name = table.nameInDatabaseCaseUnquoted().substringAfterLast('.')
        val schema = table.schemaName
        val arguments = listOfNotNull(TextColumnType() to name, schema?.let { TextColumnType() to it })
        val sql = if (schema == null) TABLE_INFO else TABLE_INFO_IN_SCHEMA
        val columns = LinkedHashMap<String, LiveColumn>()
        TransactionManager.current().exec(sql, arguments, StatementType.SELECT) { rows ->
            while (rows.next()) {
                val column = LiveColumn(rows.getString(2).orEmpty(), rows.getString(4), rows.getInt(3) == 1, rows.getInt(5))
                columns.putIfAbsent(rows.getString(1).lowercase(), column)
            }
        }
        return withRowidAlias(columns)
    }

    /**
     * Exposed writes an autoincrement primary key as `INTEGER PRIMARY KEY` without NOT NULL, and SQLite reports
     * `notnull` 0 for it although it can never be NULL; so the single `INTEGER` primary key column counts as NOT NULL.
     */
    private fun withRowidAlias(columns: Map<String, LiveColumn>): Map<String, LiveColumn> {
        val keyed = columns.entries.filter { it.value.pk > 0 }
        val key = keyed.singleOrNull() ?: return columns
        val live = key.value
        val type = live.type.trim()
        if (!type.equals("INTEGER", ignoreCase = true)) return columns
        val result = LinkedHashMap(columns)
        result[key.key] = LiveColumn(live.type, live.default, true, live.pk)
        return result
    }
}
