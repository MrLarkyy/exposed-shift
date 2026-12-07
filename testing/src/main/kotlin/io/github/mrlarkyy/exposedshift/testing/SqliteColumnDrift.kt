package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LiteralOp
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.isAutoInc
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
        val rowidAlias: Boolean = false,
    )

    private const val TABLE_INFO = "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info(?)"
    private const val TABLE_INFO_IN_SCHEMA = "SELECT name, type, \"notnull\", dflt_value, pk FROM pragma_table_info(?, ?)"
    private const val PRIMARY_KEY_INDEX = "SELECT 1 FROM pragma_index_list(?) WHERE origin = 'pk' LIMIT 1"
    private const val PRIMARY_KEY_INDEX_IN_SCHEMA = "SELECT 1 FROM pragma_index_list(?, ?) WHERE origin = 'pk' LIMIT 1"

    override fun changes(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
        ignoredColumnTypes: Set<Pair<String, String>>,
    ): ColumnDrift.Changes {
        val defaults = ArrayList<String>()
        val types = ArrayList<String>()
        val nullability = ArrayList<String>()
        for (table in tables) {
            val live = liveColumns(table)
            val tableName = identifierKey(table.nameInDatabaseCase())
            for (column in table.columns) {
                val columnName = columnKey(column.nameInDatabaseCase())
                val key = tableName to columnName
                if (key in ignoredColumns) continue
                val actual = live[columnName] ?: continue
                val label = "${table.nameInDatabaseCase()}.${column.nameInDatabaseCase()}"
                defaultLine(label, column, actual)?.let(defaults::add)
                if (key !in ignoredColumnTypes) typeLine(label, column, actual)?.let(types::add)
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

    /** The report line of an auto increment column that is not an `INTEGER PRIMARY KEY` rowid alias in the database. */
    fun notRowidAliasLine(
        column: String,
        database: String,
        tables: String,
    ): String =
        "${column.quotedForMessage()}: database ${database.quotedForMessage()} is not an INTEGER PRIMARY KEY rowid alias, " +
            "tables ${tables.quotedForMessage()} is auto incremented"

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
        if (column.columnType.isAutoInc && !actual.rowidAlias) return notRowidAliasLine(label, actual.type, declared)
        val same = SqliteAffinity.of(actual.type).isInterchangeableWith(SqliteAffinity.of(declared))
        return if (same) null else changedTypeLine(label, actual.type, declared)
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
        val parsed = TableName.parse(table.nameInDatabaseCase())
        val name = parsed.name
        val schema = parsed.schema
        val arguments = listOfNotNull(TextColumnType() to name, schema?.let { TextColumnType() to it })
        val sql = if (schema == null) TABLE_INFO else TABLE_INFO_IN_SCHEMA
        val columns = LinkedHashMap<String, LiveColumn>()
        TransactionManager.current().exec(sql, arguments, StatementType.SELECT) { rows ->
            while (rows.next()) {
                val column = LiveColumn(rows.getString(2).orEmpty(), rows.getString(4), rows.getInt(3) == 1, rows.getInt(5))
                columns.putIfAbsent(columnKey(rows.getString(1)), column)
            }
        }
        return withRowidAlias(name, schema, columns)
    }

    /**
     * A column declared `INTEGER PRIMARY KEY` is an alias of the rowid: SQLite reports `notnull` 0 for it although it
     * can never be NULL, so it counts as NOT NULL. It is an alias only when it is the single primary key column, its
     * type is exactly `INTEGER` and the primary key has no index of its own (`PRIMARY KEY DESC` and `WITHOUT ROWID`
     * tables have one).
     */
    private fun withRowidAlias(
        name: String,
        schema: String?,
        columns: Map<String, LiveColumn>,
    ): Map<String, LiveColumn> {
        val key = columns.entries.filter { it.value.pk > 0 }.singleOrNull() ?: return columns
        val live = key.value
        if (!live.type.trim().equals("INTEGER", ignoreCase = true)) return columns
        if (hasPrimaryKeyIndex(name, schema)) return columns
        val result = LinkedHashMap(columns)
        result[key.key] = LiveColumn(live.type, live.default, true, live.pk, rowidAlias = true)
        return result
    }

    private fun hasPrimaryKeyIndex(
        name: String,
        schema: String?,
    ): Boolean {
        val arguments = listOfNotNull(TextColumnType() to name, schema?.let { TextColumnType() to it })
        val sql = if (schema == null) PRIMARY_KEY_INDEX else PRIMARY_KEY_INDEX_IN_SCHEMA
        var found = false
        TransactionManager.current().exec(sql, arguments, StatementType.SELECT) { rows -> found = rows.next() }
        return found
    }
}
