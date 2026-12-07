package io.github.mrlarkyy.exposedshift.testing

import java.util.Collections

private const val MAX_LINES_PER_SECTION = 50

/**
 * What differs between the tables declared in code and the database. Every list is sorted and immutable, so the
 * same drift always renders the same text. Names come from the database and are escaped in [toString].
 *
 * On SQLite the report also lists the columns whose default, type or NOT NULL differs ([changedDefaults],
 * [changedTypes], [changedNullability]); on other databases Exposed reports those itself through [statements].
 *
 * ```
 * val report = SchemaDrift.compare(database, listOf(Items))
 * report.assertNoDrift()
 * ```
 */
public class SchemaDriftReport internal constructor(
    missingTables: List<String>,
    missingColumns: List<String>,
    unexpectedTables: List<String>,
    unexpectedColumns: List<String>,
    statements: List<String>,
    changedDefaults: List<String> = emptyList(),
    changedTypes: List<String> = emptyList(),
    changedNullability: List<String> = emptyList(),
) {
    /** Declared tables the database does not have. */
    public val missingTables: List<String> = frozen(missingTables)

    /** Declared columns the database does not have, as `table.column`. */
    public val missingColumns: List<String> = frozen(missingColumns)

    /** Tables in the database that were not declared, other than the history table and the ignored tables. */
    public val unexpectedTables: List<String> = frozen(unexpectedTables)

    /** Columns in the database that the declared tables do not have, as `table.column`, except ignored ones. */
    public val unexpectedColumns: List<String> = frozen(unexpectedColumns)

    /**
     * The statements Exposed would need to make the database match the declared tables. On PostgreSQL a statement
     * lacks the type part of a column in `ignoreColumnTypes`.
     */
    public val statements: List<String> = frozen(statements)

    /**
     * Columns whose default differs on SQLite, one line each: `"table.column": database "x", tables "y"`, with `none`
     * for no default. Empty on other databases.
     */
    public val changedDefaults: List<String> = frozen(changedDefaults)

    /**
     * Columns whose type in the database has another SQLite affinity than the declared one, one line each:
     * `"table.column": database "TEXT" (TEXT affinity), tables "INT" (INTEGER affinity)`. Lengths and spellings of the
     * same affinity are not compared. An auto increment column that is not an `INTEGER PRIMARY KEY` rowid alias in the
     * database has a second line shape: `"table.column": database "BIGINT" is not an INTEGER PRIMARY KEY rowid alias,
     * tables "INTEGER" is auto incremented`. Empty on other databases.
     */
    public val changedTypes: List<String> = frozen(changedTypes)

    /**
     * Columns whose NOT NULL differs on SQLite, one line each: `"table.column": database NULL, tables NOT NULL`.
     * Empty on other databases.
     */
    public val changedNullability: List<String> = frozen(changedNullability)

    /**
     * True if the database matches the declared tables, which on SQLite includes the column defaults, types and
     * NOT NULL.
     */
    public val isClean: Boolean
        get() =
            missingTables.isEmpty() &&
                missingColumns.isEmpty() &&
                unexpectedTables.isEmpty() &&
                unexpectedColumns.isEmpty() &&
                changedDefaults.isEmpty() &&
                changedTypes.isEmpty() &&
                changedNullability.isEmpty() &&
                statements.isEmpty()

    /**
     * Fails if the database drifted from the declared tables.
     *
     * ```
     * SchemaDrift.compare(database, listOf(Items)).assertNoDrift()
     * ```
     *
     * @throws AssertionError with the readable report as message; JUnit and kotlin.test both report it as a failed test.
     */
    public fun assertNoDrift() {
        if (!isClean) throw AssertionError(toString())
    }

    /**
     * The report as text: one section for each kind of difference, at most 50 lines each. On SQLite there are also
     * sections for the columns whose default, type or NOT NULL differs.
     */
    override fun toString(): String {
        if (isClean) return "No schema drift"
        val out = StringBuilder("Schema drift detected")
        section(out, "Missing tables", missingTables)
        section(out, "Missing columns", missingColumns)
        section(out, "Unexpected tables", unexpectedTables)
        section(out, "Unexpected columns", unexpectedColumns)
        section(out, "Changed column defaults", changedDefaults) { it }
        section(out, "Changed column types", changedTypes) { it }
        section(out, "Changed column nullability", changedNullability) { it }
        section(out, "Statements the migrations lack", statements, String::quotedStatement)
        return out.toString()
    }

    private fun section(
        out: StringBuilder,
        title: String,
        lines: List<String>,
        render: (String) -> String = String::quotedForMessage,
    ) {
        if (lines.isEmpty()) return
        out.append("\n$title (${lines.size}):")
        for (line in lines.take(MAX_LINES_PER_SECTION)) out.append("\n  - ${render(line)}")
        if (lines.size > MAX_LINES_PER_SECTION) out.append("\n  ... and ${lines.size - MAX_LINES_PER_SECTION} more")
    }

    private companion object {
        fun frozen(values: List<String>): List<String> = Collections.unmodifiableList(values.distinct().sorted())
    }
}
