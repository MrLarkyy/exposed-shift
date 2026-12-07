package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.quotedForMessage
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

private const val BYTE_ORDER_MARK = 0xFEFF

/**
 * Reads files as strict UTF-8 text within the limits. The number of bytes read never exceeds the file limit
 * plus one, whatever size the archive reports, which also covers zip bombs. One instance serves one load and
 * counts the total of the bytes it has read.
 */
internal class BoundedTextReader(
    private val limits: SqlResourceLimits,
) {
    private var total = 0L

    fun read(
        resource: String,
        open: () -> InputStream,
    ): String {
        val bytes =
            try {
                open().use { it.readNBytes(limits.maxFileBytes + 1) }
            } catch (e: IOException) {
                val stripped = IOException(e.javaClass.name)
                stripped.stackTrace = e.stackTrace
                throw UncheckedIOException("Cannot read ${render(resource)}: ${e.javaClass.simpleName}", stripped)
            }
        if (bytes.size > limits.maxFileBytes) fail(resource, "the file exceeds ${limits.maxFileBytes} bytes")
        total += bytes.size
        if (total > limits.maxTotalBytes) fail(resource, "the files of the location exceed ${limits.maxTotalBytes} bytes in total")
        val decoded =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (e: CharacterCodingException) {
                throw IllegalArgumentException("Invalid SQL migration file ${render(resource)}: the file is not valid UTF-8", e)
            }
        val text = if (decoded.isNotEmpty() && decoded[0].code == BYTE_ORDER_MARK) decoded.substring(1) else decoded
        if (text.isBlank()) fail(resource, "the file is empty")
        return text
    }

    private fun render(resource: String): String = resource.quotedForMessage(MAX_RENDERED_NAME_CHARS)

    private fun fail(
        resource: String,
        reason: String,
    ): Nothing = throw IllegalArgumentException("Invalid SQL migration file ${render(resource)}: $reason")
}
