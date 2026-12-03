package io.github.mrlarkyy.exposedshift.core.migration

private const val PREFIX = "v1:"
private const val HEX_LENGTH = 64

/**
 * The checksum of a migration's content, used to detect that an applied migration was changed.
 *
 * The algorithm is a public contract: stored values must stay comparable across releases and platforms.
 * Algorithm v1 is frozen. A different algorithm would get a new prefix (`v2:`), and `v1:` values would keep
 * parsing and keep their meaning. The algorithm applied by [ofText]:
 * 1. Remove one leading byte order mark (U+FEFF).
 * 2. Convert `\r\n` and a lone `\r` to `\n`.
 * 3. Remove trailing spaces (U+0020) and tabs (U+0009) from every line.
 * 4. Remove all line breaks at the end of the text.
 * 5. Encode the text as UTF-8. Unpaired surrogates are rejected, never replaced.
 * 6. Compute SHA-256 of the bytes.
 * 7. Write it as `v1:` followed by 64 lowercase hex digits.
 *
 * There is no Unicode normalisation (NFC and NFD text give different values), no case folding and no other
 * whitespace change: spaces inside a line, leading whitespace and blank lines between statements all count.
 *
 * For example `MigrationChecksum.ofText("abc\r\n")` is
 * `v1:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad`.
 *
 * Instances are immutable and thread-safe.
 */
public class MigrationChecksum private constructor(
    private val encoded: String,
) {
    override fun equals(other: Any?): Boolean = this === other || (other is MigrationChecksum && encoded == other.encoded)

    override fun hashCode(): Int = encoded.hashCode()

    /** The text form, `v1:` followed by 64 lowercase hex digits. [parse] reads it back. */
    override fun toString(): String = encoded

    public companion object {
        /**
         * Computes the checksum of [content] with algorithm v1.
         *
         * @throws IllegalArgumentException if [content] contains an unpaired surrogate.
         */
        @JvmStatic
        public fun ofText(content: String): MigrationChecksum = MigrationChecksum(PREFIX + ChecksumV1.hexDigest(content))

        /**
         * Reads the text form written by [toString].
         *
         * @throws IllegalArgumentException if [encoded] is not `v1:` followed by exactly 64 lowercase hex digits.
         */
        @JvmStatic
        public fun parse(encoded: String): MigrationChecksum {
            if (!encoded.startsWith(PREFIX)) {
                throw IllegalArgumentException(
                    "Invalid migration checksum ${encoded.quotedForMessage()}: unsupported or missing algorithm prefix, " +
                        "supported: \"$PREFIX\"",
                )
            }
            if (encoded.length != PREFIX.length + HEX_LENGTH) {
                throw IllegalArgumentException(
                    "Invalid migration checksum ${encoded.quotedForMessage()}: expected \"$PREFIX\" and $HEX_LENGTH " +
                        "lowercase hex digits",
                )
            }
            for (index in PREFIX.length until encoded.length) {
                val c = encoded[index]
                if (c !in '0'..'9' && c !in 'a'..'f') {
                    throw IllegalArgumentException(
                        "Invalid migration checksum ${encoded.quotedForMessage()}: position $index is not a lowercase hex digit",
                    )
                }
            }
            return MigrationChecksum(encoded)
        }
    }
}
