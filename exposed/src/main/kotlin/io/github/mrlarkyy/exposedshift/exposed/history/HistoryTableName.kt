package io.github.mrlarkyy.exposedshift.exposed.history

private const val MAX_LENGTH = 48
private const val MAX_SCHEMA_LENGTH = 63
private const val SEPARATOR = '.'

/**
 * A validated name of the history table: a table part of 1 to 48 characters of `[a-z_][a-z0-9_]*`, optionally
 * preceded by a schema part of 1 to 63 characters of the same charset and a dot (`schema.table`).
 *
 * [value] is the full text, for messages and equality; [schema] and [table] are what identifiers are built from.
 */
internal class HistoryTableName private constructor(
    val value: String,
    val schema: String?,
    val table: String,
) {
    override fun equals(other: Any?): Boolean = other is HistoryTableName && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value

    companion object {
        val DEFAULT: HistoryTableName = HistoryTableName("schema_history", null, "schema_history")

        /**
         * Validates [text], which is `table` or `schema.table`. Errors give the length or the position of the first bad
         * character, never the text.
         *
         * @throws IllegalArgumentException if the name is empty, has more than one dot, has an empty part, a table
         * part longer than 48 characters, a schema part longer than 63 characters, or a character outside
         * `[a-z_][a-z0-9_]*` in a part.
         */
        fun of(text: String): HistoryTableName {
            val dot = text.indexOf(SEPARATOR)
            if (dot < 0) {
                requireTablePart(text, "name", MAX_LENGTH)
                return HistoryTableName(text, null, text)
            }
            require(text.indexOf(SEPARATOR, dot + 1) < 0) { "Invalid history table name: the name has more than one dot" }
            val schema = text.substring(0, dot)
            val table = text.substring(dot + 1)
            require(schema.isNotEmpty()) { "Invalid history table name: the schema part is empty" }
            require(table.isNotEmpty()) { "Invalid history table name: the table part is empty" }
            requireTablePart(schema, "schema part", MAX_SCHEMA_LENGTH)
            requireTablePart(table, "table part", MAX_LENGTH)
            return HistoryTableName(text, schema, table)
        }

        private fun requireTablePart(
            part: String,
            what: String,
            maxLength: Int,
        ) {
            require(part.isNotEmpty()) { "Invalid history table name: the $what is empty" }
            require(part.length <= maxLength) {
                "Invalid history table name: the $what has ${part.length} characters, at most $maxLength"
            }
            for (index in part.indices) {
                val c = part[index]
                val valid = c in 'a'..'z' || c == '_' || (index > 0 && c in '0'..'9')
                require(valid) {
                    val where = if (what == "name") "" else " of the $what"
                    "Invalid history table name: the character at position $index$where is not allowed, " +
                        "use lower-case letters, digits and underscores, not starting with a digit"
                }
            }
        }
    }
}
