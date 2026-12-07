package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table

private val ALTER_COLUMN_TYPE =
    Regex("^ALTER\\s+TABLE\\s+($STATEMENT_NAME)\\s+ALTER\\s+COLUMN\\s+($STATEMENT_NAME)\\s+TYPE\\s", RegexOption.IGNORE_CASE)

/**
 * PostgreSQL: Exposed reports a changed column as one `ALTER TABLE t ALTER COLUMN c TYPE x, ALTER COLUMN c SET ...`
 * statement with the type part first. A column in `ignoreColumnTypes` loses that part and keeps the rest; a statement
 * with nothing left disappears. A statement of another shape is left as it is, so it still shows in the report.
 */
internal object PostgresColumnDrift : ColumnDrift {
    override fun changes(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
        ignoredColumnTypes: Set<Pair<String, String>>,
    ): ColumnDrift.Changes = ColumnDrift.EMPTY

    override fun withoutIgnoredTypes(
        statement: String,
        ignoredColumnTypes: Set<Pair<String, String>>,
    ): String? {
        if (ignoredColumnTypes.isEmpty()) return statement
        val trimmed = statement.trim()
        val match = ALTER_COLUMN_TYPE.find(trimmed) ?: return statement
        val table = match.groupValues[1]
        val column = match.groupValues[2]
        if ((identifierKey(table) to identifierKey(column)) !in ignoredColumnTypes) return statement
        val rest = trimmed.substring(match.range.last + 1)
        val next = ", ALTER COLUMN $column "
        val at = rest.indexOf(next, ignoreCase = true)
        if (at < 0) return null
        return "ALTER TABLE $table ALTER COLUMN $column ${rest.substring(at + next.length)}"
    }
}
