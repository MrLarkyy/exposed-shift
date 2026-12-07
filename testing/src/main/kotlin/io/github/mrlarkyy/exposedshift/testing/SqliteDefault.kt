package io.github.mrlarkyy.exposedshift.testing

import java.math.BigDecimal

/** A column default of SQLite after normalisation, so that equal defaults written differently compare equal. */
internal sealed interface SqliteDefault {
    /** No default: absent, empty or `NULL`. */
    data object Absent : SqliteDefault

    /** A numeric literal; [literal] is its text as written, for comparison with a text column. */
    class Number(
        val value: BigDecimal,
        val literal: String,
    ) : SqliteDefault

    /** A string literal or a bare word, which SQLite takes as text. */
    data class Text(
        val value: String,
    ) : SqliteDefault

    /** A blob literal, hex digits in lower case. */
    data class Blob(
        val hex: String,
    ) : SqliteDefault

    /** `CURRENT_TIMESTAMP`, `CURRENT_DATE` or `CURRENT_TIME`, in upper case. */
    data class Keyword(
        val name: String,
    ) : SqliteDefault

    /** Any other expression, as canonical tokens. */
    data class Expression(
        val tokens: List<String>,
    ) : SqliteDefault

    /** Text that could not be parsed, such as an unterminated quote; compared as it is. */
    data class Opaque(
        val text: String,
    ) : SqliteDefault

    /** Whether the two defaults mean the same value in a column with [affinity]. */
    fun matches(
        other: SqliteDefault,
        affinity: SqliteAffinity,
    ): Boolean {
        if (this is Number && other is Number) return value.compareTo(other.value) == 0
        if (this is Number || other is Number) return numberAgainstText(this, other, affinity)
        return this == other
    }

    private companion object {
        fun numberAgainstText(
            first: SqliteDefault,
            second: SqliteDefault,
            affinity: SqliteAffinity,
        ): Boolean {
            val number = first as? Number ?: second as? Number ?: return false
            val text = first as? Text ?: second as? Text ?: return false
            if (affinity == SqliteAffinity.TEXT) return text.value == number.literal
            if (!affinity.isNumeric) return false
            val parsed = SqliteDefaultText.numberOrNull(text.value) ?: return false
            return parsed.value.compareTo(number.value) == 0
        }
    }
}
