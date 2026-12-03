package io.github.mrlarkyy.exposedshift.core.migration

private const val MAX_DESCRIPTION_LENGTH = 200

/**
 * The metadata of one migration, independent of how it is loaded or run.
 *
 * The [description] is validated: it must not be blank, has at most 200 characters, and must not contain
 * control characters, line or paragraph separators (U+2028, U+2029), unpaired surrogates, or invisible format
 * characters (such as line breaks, tabs, U+200B or the bidirectional override U+202E), which would corrupt
 * history rows and logs. Tag characters (U+E0020..U+E007F) are format characters too, so tag-sequence flag emoji
 * are refused. Which characters count as format characters follows the Unicode tables of the running JDK, so a
 * description valid on a newer JDK may be rejected or accepted differently on another.
 *
 * Instances are immutable and thread-safe.
 *
 * ```
 * val migration = Migration(
 *     MigrationVersion.parse("2"),
 *     "add users",
 *     MigrationKind.SQL,
 *     MigrationChecksum.ofText("CREATE TABLE users (id INT);"),
 * )
 * ```
 *
 * @property version the version, unique within a [MigrationSet].
 * @property description a short human-readable description.
 * @property kind the source the migration is written in.
 * @property checksum the checksum of the migration content.
 * @throws IllegalArgumentException if [description] is invalid.
 */
public class Migration(
    public val version: MigrationVersion,
    public val description: String,
    public val kind: MigrationKind,
    public val checksum: MigrationChecksum,
) {
    init {
        if (description.isBlank()) fail("the description is blank")
        if (description.length > MAX_DESCRIPTION_LENGTH) {
            fail("the description has ${description.length} characters, at most $MAX_DESCRIPTION_LENGTH")
        }
        var index = 0
        while (index < description.length) {
            val c = description[index]
            if (c.isSurrogate() && !(c.isHighSurrogate() && index + 1 < description.length && description[index + 1].isLowSurrogate())) {
                fail("the description has an unpaired surrogate at position $index")
            }
            val codePoint = description.codePointAt(index)
            val type = Character.getType(codePoint)
            if (type == Character.CONTROL.toInt() ||
                type == Character.FORMAT.toInt() ||
                type == Character.LINE_SEPARATOR.toInt() ||
                type == Character.PARAGRAPH_SEPARATOR.toInt()
            ) {
                fail("disallowed control or invisible character at position $index")
            }
            index += Character.charCount(codePoint)
        }
    }

    private fun fail(reason: String): Nothing =
        throw IllegalArgumentException("Invalid migration ${version.toString().quotedForMessage()}: $reason")

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Migration) return false
        return version == other.version && description == other.description && kind == other.kind && checksum == other.checksum
    }

    override fun hashCode(): Int {
        var result = version.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + checksum.hashCode()
        return result
    }

    override fun toString(): String =
        "Migration(version=$version, description=${description.quotedForMessage()}, kind=$kind, checksum=$checksum)"
}
