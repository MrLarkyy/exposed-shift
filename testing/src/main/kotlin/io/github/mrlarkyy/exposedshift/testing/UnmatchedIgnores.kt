package io.github.mrlarkyy.exposedshift.testing

private const val MAX_LISTED = 20

/**
 * Finds the ignore entries of a [SchemaDriftConfig] that match nothing, so a misspelt, renamed or dropped name is not
 * silently accepted. All names are lower case identifier keys.
 */
internal object UnmatchedIgnores {
    /**
     * The entries that match nothing, each rendered as `<option> "<table.column>"`, in the order `ignoreTables`,
     * `ignoreColumns`, `ignoreColumnTypes` and the insertion order within one option.
     *
     * An `ignoreTables` entry matches a declared table or a live table; an `ignoreColumns` entry a declared column of a
     * declared table or a live column of a compared table; an `ignoreColumnTypes` entry a declared column only.
     *
     * @param declaredColumns the column names of every declared table, by table.
     * @param liveTables the tables of the database.
     * @param liveColumns the column names the database has in each compared table, by table.
     */
    fun find(
        config: SchemaDriftConfig,
        declaredColumns: Map<String, Set<String>>,
        liveTables: Set<String>,
        liveColumns: Map<String, Set<String>>,
    ): List<String> {
        val unmatched = ArrayList<String>()
        for (table in config.ignoredTableEntries) {
            if (table !in declaredColumns && table !in liveTables) unmatched.add("ignoreTables ${table.quotedForMessage()}")
        }
        for ((table, column) in config.ignoredColumns) {
            val declared = column in declaredColumns[table].orEmpty()
            val live = column in liveColumns[table].orEmpty()
            if (!declared && !live) unmatched.add("ignoreColumns ${"$table.$column".quotedForMessage()}")
        }
        for ((table, column) in config.ignoredColumnTypes) {
            if (column !in declaredColumns[table].orEmpty()) {
                unmatched.add("ignoreColumnTypes ${"$table.$column".quotedForMessage()}")
            }
        }
        return unmatched
    }

    /** The error text for [entries], at most 20 of them listed. */
    fun message(entries: List<String>): String {
        val listed = entries.take(MAX_LISTED).joinToString(", ")
        val more = if (entries.size > MAX_LISTED) ", ... and ${entries.size - MAX_LISTED} more" else ""
        return "SchemaDrift options match nothing, so they hide nothing; correct or remove them: $listed$more"
    }
}
