package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.FileSystemNotFoundException
import java.nio.file.Path

private const val NESTED_PREFIX = "nested:"
private const val FILE_PREFIX = "file:"
private const val ENTRY_SEPARATOR = "!/"
private const val NESTED_SEPARATOR = "/!"
private const val JAR_SUFFIX = ".jar"
private const val HEX_RADIX = 16
private const val PERCENT = '%'.code

/**
 * A `jar:` URL that points into a directory of a jar through a second separator, as Spring Boot writes the
 * location of the application classes: `jar:file:<jar>!/BOOT-INF/classes!/<location>` and
 * `jar:nested:<jar>/!BOOT-INF/classes/!/<location>`, or of a jar inside the outer jar, as in
 * `jar:file:<jar>!/BOOT-INF/lib/dep.jar!/<location>`. A plain `jar:file:<jar>!/<location>` is not nested.
 */
internal sealed interface NestedJarUrl {
    /** The directory inside the jar that the location is relative to, such as `BOOT-INF/classes`. */
    val directory: String

    /** The location inside [directory], without leading or trailing slash. */
    val location: String

    /** A location below a directory of a local jar file. */
    data class Directory(
        val outerJar: Path,
        override val directory: String,
        override val location: String,
    ) : NestedJarUrl

    /**
     * A location inside a jar that is itself an entry of a local jar file, such as `BOOT-INF/lib/dep.jar`. It is
     * read through the connection the launcher that produced the URL returns, never by extracting the inner jar.
     */
    data class JarInJar(
        val outerJar: Path,
        override val directory: String,
        override val location: String,
    ) : NestedJarUrl

    companion object {
        /**
         * Parses the path of a `jar:` URL, the text after `jar:`.
         *
         * @return null if the URL is not nested (the plain jar code handles it).
         * @throws IllegalArgumentException if the URL is nested but not acceptable: the outer jar is not a local
         *   file, a part has an empty, `.` or `..` segment, a `\`, a leading `/`, an invalid percent escape, or
         *   the nesting is deeper than one directory of one jar.
         */
        fun parse(path: String): NestedJarUrl? {
            val modern = path.startsWith(NESTED_PREFIX)
            val rest = if (modern) path.substring(NESTED_PREFIX.length) else path
            val separator = if (modern) NESTED_SEPARATOR else ENTRY_SEPARATOR
            val first = rest.indexOf(separator)
            if (first < 0) return null
            val inner = rest.substring(first + separator.length)
            val second = inner.indexOf(ENTRY_SEPARATOR)
            if (second < 0) return null
            val rawDirectory = inner.substring(0, second)
            val rawLocation = inner.substring(second + ENTRY_SEPARATOR.length)
            require('!' !in rawDirectory && '!' !in rawLocation) { "more than one level of nesting is not supported" }
            val outer = rest.substring(0, first)
            val outerJar = outerFile(outer, modern)
            val directory = part("directory", rawDirectory)
            val location = part("location", rawLocation)
            return if (directory.endsWith(JAR_SUFFIX, ignoreCase = true)) {
                JarInJar(outerJar, directory, location)
            } else {
                Directory(outerJar, directory, location)
            }
        }

        private fun outerFile(
            outer: String,
            modern: Boolean,
        ): Path {
            val text =
                if (modern) {
                    FILE_PREFIX + if (outer.startsWith("/")) outer else "/$outer"
                } else {
                    require(outer.startsWith(FILE_PREFIX)) {
                        val shown = outer.quotedForMessage(MAX_RENDERED_NAME_CHARS)
                        "the outer jar $shown is not a local file, only \"file:\" jars are supported"
                    }
                    outer
                }
            val uri =
                try {
                    URI(text)
                } catch (e: URISyntaxException) {
                    throw IllegalArgumentException("the outer jar is not a valid file URL: ${e.reason}", e)
                }
            require(uri.authority == null) { "the outer jar is not a local file, only \"file:\" jars are supported" }
            return try {
                Path.of(uri)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("the outer jar is not a valid local file URL", e)
            } catch (e: FileSystemNotFoundException) {
                throw IllegalArgumentException("the outer jar is not a local file", e)
            }
        }

        private fun part(
            name: String,
            raw: String,
        ): String =
            try {
                ClasspathLocation.parse(decode(raw)).value
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("the nested $name is invalid: ${e.message}", e)
            }

        private fun decode(text: String): String {
            if (text.indexOf('%') < 0) return text
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = ByteArrayOutputStream(bytes.size)
            var index = 0
            while (index < bytes.size) {
                val b = bytes[index].toInt() and 0xFF
                if (b == PERCENT) {
                    require(index + 2 < bytes.size) { "a percent escape is incomplete" }
                    val high = Character.digit(bytes[index + 1].toInt().toChar(), HEX_RADIX)
                    val low = Character.digit(bytes[index + 2].toInt().toChar(), HEX_RADIX)
                    require(high >= 0 && low >= 0) { "a percent escape is not two hexadecimal digits" }
                    out.write(high * HEX_RADIX + low)
                    index += 3
                } else {
                    out.write(b)
                    index++
                }
            }
            return try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray()))
                    .toString()
            } catch (e: CharacterCodingException) {
                throw IllegalArgumentException("a percent escape does not decode to valid UTF-8", e)
            }
        }
    }
}
