package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage

private const val MAX_LOCATION_LENGTH = 255
private const val CLASSPATH_PREFIX = "classpath:"

internal const val MAX_RENDERED_NAME_CHARS = 300

/** A validated classpath directory such as `db/migration`, without leading or trailing slash. */
internal class ClasspathLocation private constructor(
    val value: String,
) {
    fun resourcePath(name: String): String = "$value/$name"

    override fun toString(): String = value

    companion object {
        fun parse(text: String): ClasspathLocation {
            if (text.isEmpty() || text.length > MAX_LOCATION_LENGTH) {
                fail(text, "length ${text.length} is not 1 to $MAX_LOCATION_LENGTH")
            }
            if (text.startsWith(CLASSPATH_PREFIX)) fail(text, "write the location without the \"$CLASSPATH_PREFIX\" prefix")
            val end = if (text.endsWith('/')) text.length - 1 else text.length
            if (end == 0) fail(text, "the location is empty")
            if (text[0] == '/') fail(text, "a leading slash is not allowed")
            var segmentStart = 0
            for (index in 0..end) {
                if (index < end && text[index] != '/') {
                    val c = text[index]
                    val allowed = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '-'
                    if (!allowed) fail(text, "the character at position $index is not one of A-Z a-z 0-9 . _ - or a separating /")
                } else {
                    val length = index - segmentStart
                    if (length == 0) fail(text, "empty segment at position $index")
                    if (length <= 2 && text.regionMatches(segmentStart, "..", 0, length)) {
                        fail(text, "the segment \".\" or \"..\" at position $segmentStart is not allowed")
                    }
                    segmentStart = index + 1
                }
            }
            return ClasspathLocation(text.substring(0, end))
        }

        private fun fail(
            text: String,
            reason: String,
        ): Nothing =
            throw IllegalArgumentException(
                "Invalid classpath location ${text.quotedForMessage(MAX_RENDERED_NAME_CHARS)}: $reason",
            )
    }
}
