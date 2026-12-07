package io.github.mrlarkyy.exposedshift.testing

internal const val NAME_PART = "(?:\"(?:[^\"]++|\"\")*+\"|`(?:[^`]++|``)*+`|[^\\s\".`(,]++)"

/**
 * A table, column or index name in a statement, with an optional schema: each part is quoted (and may then hold
 * spaces) or a run of characters that cannot start another token. The three forms start with different characters,
 * so the pattern never backtracks into another reading.
 */
internal const val STATEMENT_NAME = "$NAME_PART(?:\\.$NAME_PART)*+"

private val LEADING_NAME = Regex("^$STATEMENT_NAME")
private val ALTER_COLUMN =
    Regex(
        "^alter\\s+table\\s+(?:if\\s+exists\\s+)?($STATEMENT_NAME)\\s+(?:add|drop|alter|modify|change)\\s+" +
            "(?:column\\s+)?(?:if\\s+(?:not\\s+)?exists\\s+)?($STATEMENT_NAME)",
        RegexOption.IGNORE_CASE,
    )
private val CREATE_INDEX =
    Regex(
        "^create\\s+(?:\\w+\\s+)*?index\\s+(?:if\\s+not\\s+exists\\s+)?$STATEMENT_NAME\\s+on\\s+" +
            "($STATEMENT_NAME)\\s*\\((.*)\\)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
private val ADD_UNIQUE_CONSTRAINT =
    Regex(
        "^alter\\s+table\\s+(?:if\\s+exists\\s+)?($STATEMENT_NAME)\\s+add\\s+constraint\\s+$STATEMENT_NAME" +
            "\\s+unique\\s*\\((.*)\\)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
private val DROP_INDEX = Regex("^drop\\s+index\\s+(?:if\\s+exists\\s+)?($STATEMENT_NAME)", RegexOption.IGNORE_CASE)
private val FOREIGN_KEY_INDEX = Regex("^(.+)_index_[0-9a-f]+(?:_[0-9]+)?$")
private val CONSTRAINT_WORDS = setOf("constraint", "primary", "foreign", "unique", "check", "index", "key", "fulltext")

/**
 * The lower-case name of a table or column without quotes and schema, for case-insensitive matching. A dot inside a
 * quoted name is part of the name; only a dot between quoted or plain parts separates the schema.
 */
internal fun identifierKey(name: String): String = TableName.parse(name).name.lowercase()

/** The lower-case name of a column without quotes; a dot in it is part of the name, never a schema separator. */
internal fun columnKey(name: String): String = name.filterNot { it == '"' || it == '`' }.lowercase()

/**
 * Decides which statements of Exposed are noise rather than drift, by the shape of the statement: a column change
 * or index on an ignored column, and the index that databases such as H2 create for a foreign key, which Exposed
 * then wants to drop even on a schema it created itself. A statement of another shape is never filtered, so an
 * unknown shape shows up in the report.
 */
internal class DriftStatementFilter(
    private val ignoredColumns: Set<Pair<String, String>>,
    private val foreignKeyNames: Set<String>,
) {
    fun isNoise(statement: String): Boolean = touchesIgnoredColumn(statement.trim()) || dropsForeignKeyIndex(statement.trim())

    private fun touchesIgnoredColumn(statement: String): Boolean {
        if (ignoredColumns.isEmpty()) return false
        ALTER_COLUMN.find(statement)?.let { match ->
            val column = match.groupValues[2]
            if (!column.isConstraintWord()) return (identifierKey(match.groupValues[1]) to columnKey(column)) in ignoredColumns
        }
        val indexed = CREATE_INDEX.find(statement) ?: ADD_UNIQUE_CONSTRAINT.find(statement) ?: return false
        return listsIgnoredColumn(identifierKey(indexed.groupValues[1]), indexed.groupValues[2])
    }

    private fun listsIgnoredColumn(
        table: String,
        columnList: String,
    ): Boolean =
        columnList.split(',').any { part ->
            val column = LEADING_NAME.find(part.trim())?.value.orEmpty()
            column.isNotEmpty() && (table to columnKey(column)) in ignoredColumns
        }

    private fun dropsForeignKeyIndex(statement: String): Boolean {
        val index = identifierKey(DROP_INDEX.find(statement)?.groupValues?.get(1) ?: return false)
        if (index in foreignKeyNames) return true
        val constraint = FOREIGN_KEY_INDEX.find(index)?.groupValues?.get(1) ?: return false
        return constraint in foreignKeyNames
    }

    private fun String.isConstraintWord(): Boolean = !startsWith('"') && !startsWith('`') && lowercase() in CONSTRAINT_WORDS
}
