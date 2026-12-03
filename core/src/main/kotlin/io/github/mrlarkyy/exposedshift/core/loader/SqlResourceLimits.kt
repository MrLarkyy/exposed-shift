package io.github.mrlarkyy.exposedshift.core.loader

/**
 * The bounds applied while SQL migration files are read from the classpath. File names and contents are
 * untrusted, so each bound is checked before the data is used and a violation fails with an error naming the
 * file or the location.
 *
 * All values must be positive; [maxFileBytes] must be below [Int.MAX_VALUE]. Later releases add further limits as
 * new constructor overloads, so this class stays source and binary compatible.
 *
 * Instances are immutable and thread-safe.
 *
 * ```
 * val limits = SqlResourceLimits(maxFileBytes = 256 * 1024)
 * ```
 *
 * @property maxFileBytes the largest accepted file, in bytes of UTF-8. Default 1 MiB.
 * @property maxFiles the largest accepted number of files, of any name, directly in one location. Default 10,000.
 * @property maxFileNameLength the longest accepted file name, in characters. Default 255.
 * @property maxTotalBytes the largest accepted sum of file sizes in one location, in bytes. Default 64 MiB.
 * @throws IllegalArgumentException if a value is not positive or [maxFileBytes] is [Int.MAX_VALUE] or more.
 */
public class SqlResourceLimits(
    public val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
    public val maxFiles: Int = DEFAULT_MAX_FILES,
    public val maxFileNameLength: Int = DEFAULT_MAX_FILE_NAME_LENGTH,
    public val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    init {
        require(maxFileBytes in 1 until Int.MAX_VALUE) { "maxFileBytes must be 1 to ${Int.MAX_VALUE - 1}, was $maxFileBytes" }
        require(maxFiles > 0) { "maxFiles must be positive, was $maxFiles" }
        require(maxFileNameLength > 0) { "maxFileNameLength must be positive, was $maxFileNameLength" }
        require(maxTotalBytes > 0) { "maxTotalBytes must be positive, was $maxTotalBytes" }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is SqlResourceLimits &&
                    maxFileBytes == other.maxFileBytes &&
                    maxFiles == other.maxFiles &&
                    maxFileNameLength == other.maxFileNameLength &&
                    maxTotalBytes == other.maxTotalBytes
            )

    override fun hashCode(): Int {
        var result = maxFileBytes
        result = 31 * result + maxFiles
        result = 31 * result + maxFileNameLength
        result = 31 * result + maxTotalBytes.hashCode()
        return result
    }

    override fun toString(): String =
        "SqlResourceLimits(maxFileBytes=$maxFileBytes, maxFiles=$maxFiles, " +
            "maxFileNameLength=$maxFileNameLength, maxTotalBytes=$maxTotalBytes)"

    public companion object {
        private const val DEFAULT_MAX_FILE_BYTES = 1024 * 1024
        private const val DEFAULT_MAX_FILES = 10_000
        private const val DEFAULT_MAX_FILE_NAME_LENGTH = 255
        private const val DEFAULT_MAX_TOTAL_BYTES = 64L * 1024 * 1024

        /** The default limits: 1 MiB per file, 10,000 files, 255-character names, 64 MiB in total. */
        @JvmField
        public val DEFAULT: SqlResourceLimits = SqlResourceLimits()
    }
}
