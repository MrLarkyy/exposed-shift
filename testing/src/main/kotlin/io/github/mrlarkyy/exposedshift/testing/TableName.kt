package io.github.mrlarkyy.exposedshift.testing

private val PART = Regex(NAME_PART)

/**
 * A table name split into its optional [schema] and its [name], both without quotes. A dot inside a quoted part is
 * part of that part, so `"my.table"` is the table `my.table` and not the table `table` of the schema `my`.
 */
internal data class TableName(
    val schema: String?,
    val name: String,
) {
    companion object {
        /**
         * Splits [text] at the dots outside double quotes and backticks. A text that is not a dotted run of quoted or
         * plain parts is split at its last dot with the quotes dropped.
         */
        fun parse(text: String): TableName {
            val parts = parts(text) ?: return fallback(text)
            val schema = parts.dropLast(1).joinToString(".").takeIf { parts.size > 1 }
            return TableName(schema, parts.last())
        }

        /**
         * The lower-case key of the table that a name listed by Exposed refers to: without the leading `scope.` when it
         * has one, else without whatever schema precedes the last dot. A [scope] that is empty (SQLite) leaves the name
         * whole, since a listed name has no schema there.
         */
        fun listedKey(
            listed: String,
            scope: String,
        ): String {
            val name =
                when {
                    scope.isEmpty() -> listed
                    listed.startsWith("$scope.", ignoreCase = true) -> listed.substring(scope.length + 1)
                    else -> listed.substringAfterLast('.')
                }
            return name.lowercase()
        }

        private fun parts(text: String): List<String>? {
            val result = ArrayList<String>(2)
            val matcher = PART.toPattern().matcher(text)
            var start = 0
            while (true) {
                matcher.region(start, text.length)
                if (!matcher.lookingAt()) return null
                result.add(unquote(matcher.group()))
                start = matcher.end()
                if (start == text.length) return result
                if (text[start] != '.') return null
                start++
            }
        }

        private fun unquote(part: String): String {
            val quote = part.first()
            if ((quote != '"' && quote != '`') || part.length < 2) return part
            return part.substring(1, part.length - 1).replace("$quote$quote", quote.toString())
        }

        private fun fallback(text: String): TableName {
            val bare = text.filterNot { it == '"' || it == '`' }
            return TableName(bare.substringBeforeLast('.', "").takeIf { it.isNotEmpty() }, bare.substringAfterLast('.'))
        }
    }
}
