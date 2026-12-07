package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect

/**
 * Finds the columns whose default, type or nullability in the database differs from the declared one, for a dialect
 * where Exposed does not report that itself, and rewrites the statements of Exposed where a dialect needs it (see
 * [withoutIgnoredTypes]). The dialect is chosen in [forDialect] and nowhere else.
 */
internal fun interface ColumnDrift {
    /**
     * The differing columns of the present [tables], except the [ignoredColumns] (lower-case table and column names),
     * one report line each; the columns in [ignoredColumnTypes] (same form) only skip their type line. Must run inside
     * a transaction.
     */
    fun changes(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
        ignoredColumnTypes: Set<Pair<String, String>>,
    ): Changes

    /**
     * The [statement] of Exposed without the part that changes the type of a column in [ignoredColumnTypes] (lower-case
     * table and column names), or null when nothing is left of it. The default keeps every statement.
     */
    fun withoutIgnoredTypes(
        statement: String,
        ignoredColumnTypes: Set<Pair<String, String>>,
    ): String? = statement

    /** The report lines of the three kinds of column difference. */
    class Changes(
        val defaults: List<String>,
        val types: List<String>,
        val nullability: List<String>,
    )

    companion object {
        /** No differences. */
        val EMPTY = Changes(emptyList(), emptyList(), emptyList())

        private val NONE = ColumnDrift { _, _, _ -> EMPTY }

        /** The strategy for [dialect]: a comparison on SQLite, the type part of a statement on PostgreSQL, nothing else. */
        fun forDialect(dialect: DatabaseDialect): ColumnDrift =
            when (dialect) {
                is SQLiteDialect -> SqliteColumnDrift
                is PostgreSQLDialect -> PostgresColumnDrift
                else -> NONE
            }
    }
}
