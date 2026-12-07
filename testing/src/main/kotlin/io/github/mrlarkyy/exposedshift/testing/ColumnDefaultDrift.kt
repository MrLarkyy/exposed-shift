package io.github.mrlarkyy.exposedshift.testing

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.vendors.DatabaseDialect
import org.jetbrains.exposed.v1.core.vendors.SQLiteDialect

/**
 * Finds the columns whose default in the database differs from the declared one, for a dialect where Exposed does not
 * report that itself. The dialect is chosen in [forDialect] and nowhere else.
 */
internal fun interface ColumnDefaultDrift {
    /**
     * One report line for each column of the present [tables] whose default differs, except the [ignoredColumns]
     * (lower-case table and column names). Must run inside a transaction.
     */
    fun changedDefaults(
        tables: List<Table>,
        ignoredColumns: Set<Pair<String, String>>,
    ): List<String>

    companion object {
        private val NONE = ColumnDefaultDrift { _, _ -> emptyList() }

        /** The strategy for [dialect]: a comparison on SQLite, nothing on the others. */
        fun forDialect(dialect: DatabaseDialect): ColumnDefaultDrift = if (dialect is SQLiteDialect) SqliteColumnDefaultDrift else NONE
    }
}
