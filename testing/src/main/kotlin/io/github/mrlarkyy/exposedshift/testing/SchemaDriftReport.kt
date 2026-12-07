package io.github.mrlarkyy.exposedshift.testing

import java.util.Collections

private const val MAX_LINES_PER_SECTION = 50

/**
 * What differs between the tables declared in code and the database. Every list is sorted and immutable, so the
 * same drift always renders the same text. Names come from the database and are escaped in [toString].
 *
 * On SQLite a changed column default makes [isClean] false while every list here stays empty; only [toString] and
 * [assertNoDrift] name those columns.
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
) {
    /** Declared tables the database does not have. */
    public val missingTables: List<String> = frozen(missingTables)

    /** Declared columns the database does not have, as `table.column`. */
    public val missingColumns: List<String> = frozen(missingColumns)

    /** Tables in the database that were not declared, other than the history table and the ignored tables. */
    public val unexpectedTables: List<String> = frozen(unexpectedTables)

    /** Columns in the database that the declared tables do not have, as `table.column`, except ignored ones. */
    public val unexpectedColumns: List<String> = frozen(unexpectedColumns)

    /** The statements Exposed would need to make the database match the declared tables. */
    public val statements: List<String> = frozen(statements)

    /** Columns whose default differs on SQLite, one rendered line each; empty on other databases. */
    internal val changedDefaults: List<String> = frozen(changedDefaults)

    /**
     * True if the database matches the declared tables. On SQLite it is also false when only a column default changed:
     * the public lists can all be empty then, and [toString] names the columns under `Changed column defaults`.
     */
    public val isClean: Boolean
        get() =
            missingTables.isEmpty() &&
                missingColumns.isEmpty() &&
                unexpectedTables.isEmpty() &&
                unexpectedColumns.isEmpty() &&
                changedDefaults.isEmpty() &&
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
     * The report as text: one section for each kind of difference, at most 50 lines each. On SQLite a section lists
     * the columns whose default differs.
     */
    override fun toString(): String {
        if (isClean) return "No schema drift"
        val out = StringBuilder("Schema drift detected")
        section(out, "Missing tables", missingTables)
        section(out, "Missing columns", missingColumns)
        section(out, "Unexpected tables", unexpectedTables)
        section(out, "Unexpected columns", unexpectedColumns)
        section(out, "Changed column defaults", changedDefaults) { it }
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
