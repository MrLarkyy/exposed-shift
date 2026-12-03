package io.github.mrlarkyy.exposedshift.exposed.history

private const val MAX_LENGTH = 48

/** A validated name of the history table: 1 to 48 characters of `[a-z_][a-z0-9_]*`. */
internal class HistoryTableName private constructor(
    val value: String,
) {
    override fun equals(other: Any?): Boolean = other is HistoryTableName && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value

    companion object {
        val DEFAULT: HistoryTableName = HistoryTableName("schema_history")

        /**
         * Validates [text]. Errors give the length or the position of the first bad character, never the text.
         *
         * @throws IllegalArgumentException if the name is empty, longer than 48 characters or has a character
         * outside `[a-z_][a-z0-9_]*`.
         */
        fun of(text: String): HistoryTableName {
            require(text.isNotEmpty()) { "Invalid history table name: the name is empty" }
            require(text.length <= MAX_LENGTH) {
                "Invalid history table name: the name has ${text.length} characters, at most $MAX_LENGTH"
            }
            for (index in text.indices) {
                val c = text[index]
                val valid = c in 'a'..'z' || c == '_' || (index > 0 && c in '0'..'9')
                require(valid) {
                    "Invalid history table name: the character at position $index is not allowed, " +
                        "use lower-case letters, digits and underscores, not starting with a digit"
                }
            }
            return HistoryTableName(text)
        }
    }
}
