package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect

/**
 * Finds the columns whose default, type or nullability in the database differs from the declared one, for a dialect
 * where Exposed does not report that itself. The dialect is chosen in [forDialect] and nowhere else.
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

        /** The strategy for [dialect]: a comparison on SQLite, nothing on the others. */
        fun forDialect(dialect: DatabaseDialect): ColumnDrift = if (dialect is SQLiteDialect) SqliteColumnDrift else NONE
    }
}
