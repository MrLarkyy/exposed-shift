package io.github.mrlarkyy.exposedshift.core.migration

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

private const val BOM = '\uFEFF'
private const val HEX_DIGITS = "0123456789abcdef"

/** Checksum algorithm v1, see [MigrationChecksum]. Stateless, a new digest is created per call. */
internal object ChecksumV1 {
    fun hexDigest(content: String): String {
        val normalised = normalise(content)
        val encoded = encodeStrictly(normalised)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(encoded)
        val bytes = digest.digest()
        val hex = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val b = bytes[index].toInt() and 0xFF
            hex[index * 2] = HEX_DIGITS[b shr 4]
            hex[index * 2 + 1] = HEX_DIGITS[b and 0xF]
        }
        return String(hex)
    }

    private fun encodeStrictly(text: CharSequence): ByteBuffer {
        val encoder = Charsets.UTF_8.newEncoder()
        encoder.onMalformedInput(CodingErrorAction.REPORT)
        encoder.onUnmappableCharacter(CodingErrorAction.REPORT)
        try {
            return encoder.encode(CharBuffer.wrap(text))
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("Migration content is not valid Unicode text (unpaired surrogate): ${e.message}", e)
        }
    }

    private fun normalise(content: String): CharSequence {
        val out = StringBuilder(content.length)
        var lineStart = 0
        var index = if (content.isNotEmpty() && content[0] == BOM) 1 else 0
        while (index < content.length) {
            val c = content[index]
            if (c == '\r' || c == '\n') {
                trimLineEnd(out, lineStart)
                out.append('\n')
                lineStart = out.length
                if (c == '\r' && index + 1 < content.length && content[index + 1] == '\n') index++
            } else {
                out.append(c)
            }
            index++
        }
        trimLineEnd(out, lineStart)
        var end = out.length
        while (end > 0 && out[end - 1] == '\n') end--
        out.setLength(end)
        return out
    }

    private fun trimLineEnd(
        out: StringBuilder,
        lineStart: Int,
    ) {
        var end = out.length
        while (end > lineStart && (out[end - 1] == ' ' || out[end - 1] == '\t')) end--
        out.setLength(end)
    }
}
