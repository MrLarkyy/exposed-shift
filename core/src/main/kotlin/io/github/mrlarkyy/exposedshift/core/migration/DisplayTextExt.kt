package io.github.mrlarkyy.exposedshift.core.migration

/**
 * Returns the reason why this text is not valid display text, or null if it is valid. [subject] names the text in
 * the reason (for example `description`). Display text is not blank, has at most [maxLength] characters, no
 * unpaired surrogate, and no control, format, line separator or paragraph separator character.
 */
internal fun String.displayTextProblem(
    subject: String,
    maxLength: Int,
): String? {
    if (isBlank()) return "the $subject is blank"
    if (length > maxLength) return "the $subject has $length characters, at most $maxLength"
    var index = 0
    while (index < length) {
        val c = this[index]
        if (c.isSurrogate() && !(c.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate())) {
            return "the $subject has an unpaired surrogate at position $index"
        }
        val codePoint = codePointAt(index)
        val type = Character.getType(codePoint)
        if (type == Character.CONTROL.toInt() ||
            type == Character.FORMAT.toInt() ||
            type == Character.LINE_SEPARATOR.toInt() ||
            type == Character.PARAGRAPH_SEPARATOR.toInt()
        ) {
            return "disallowed control or invisible character at position $index"
        }
        index += Character.charCount(codePoint)
    }
    return null
}
