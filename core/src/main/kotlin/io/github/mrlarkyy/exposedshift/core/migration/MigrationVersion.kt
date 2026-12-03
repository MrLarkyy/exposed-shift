package io.github.mrlarkyy.exposedshift.core.migration

private const val MAX_LENGTH = 64
private const val MAX_SEGMENT_DIGITS = 18
private const val ACCEPTED_FORMS = "accepted: 1, 1.2, 2024.10.01"

/**
 * The version of a migration: dot-separated segments of ASCII digits, such as `1`, `1.2` or `2024.10.01`.
 *
 * Rules, which are part of the compatibility contract:
 * - The text has 1 to 64 characters. Each segment has 1 to 18 digits `0-9` (no sign, no whitespace, no other
 *   Unicode digits) and segments are separated by a single `.`.
 * - Versions are compared numerically, segment by segment. A missing segment counts as `0`, so `1`, `1.0`
 *   and `1.0.0` are equal, `1.01` equals `1.1`, and `1.9 < 1.10 < 2 < 2024.10.01`.
 * - [equals], [hashCode] and [compareTo] agree with each other. [toString] returns the text as written, so
 *   compare parsed versions, never their texts.
 *
 * Instances are immutable and thread-safe.
 *
 * ```
 * val version = MigrationVersion.parse("2024.10.01")
 * check(MigrationVersion.parse("1.9") < MigrationVersion.parse("1.10"))
 * ```
 */
public class MigrationVersion private constructor(
    private val text: String,
    private val segments: LongArray,
) : Comparable<MigrationVersion> {
    override fun compareTo(other: MigrationVersion): Int {
        val common = if (segments.size < other.segments.size) segments.size else other.segments.size
        for (index in 0 until common) {
            val order = segments[index].compareTo(other.segments[index])
            if (order != 0) return order
        }
        return segments.size.compareTo(other.segments.size)
    }

    override fun equals(other: Any?): Boolean = this === other || (other is MigrationVersion && segments.contentEquals(other.segments))

    override fun hashCode(): Int = segments.contentHashCode()

    /** The version text as it was written. */
    override fun toString(): String = text

    public companion object {
        /**
         * Parses [text] into a version.
         *
         * @throws IllegalArgumentException if [text] is empty, longer than 64 characters or not a valid version.
         */
        @JvmStatic
        public fun parse(text: String): MigrationVersion {
            if (text.isEmpty() || text.length > MAX_LENGTH) {
                fail(text, "length ${text.length} is not 1 to $MAX_LENGTH")
            }
            var segmentCount = 1
            for (c in text) if (c == '.') segmentCount++
            val values = LongArray(segmentCount)
            var segment = 0
            var digits = 0
            var value = 0L
            for (index in text.indices) {
                val c = text[index]
                if (c in '0'..'9') {
                    digits++
                    if (digits > MAX_SEGMENT_DIGITS) {
                        fail(text, "more than $MAX_SEGMENT_DIGITS digits in segment ${segment + 1}")
                    }
                    value = value * 10 + (c - '0')
                } else if (c == '.') {
                    if (digits == 0) fail(text, "empty segment before the dot at position $index")
                    values[segment++] = value
                    digits = 0
                    value = 0L
                } else {
                    failWithForms(text, "unexpected character at position $index")
                }
            }
            if (digits == 0) fail(text, "empty segment at the end")
            values[segment] = value
            var significant = segmentCount
            while (significant > 1 && values[significant - 1] == 0L) significant--
            return MigrationVersion(text, values.copyOf(significant))
        }

        private fun fail(
            text: String,
            reason: String,
        ): Nothing = throw IllegalArgumentException("Invalid version ${text.quotedForMessage()}: $reason")

        private fun failWithForms(
            text: String,
            reason: String,
        ): Nothing = throw IllegalArgumentException("Invalid version ${text.quotedForMessage()}: $reason; $ACCEPTED_FORMS")
    }
}
