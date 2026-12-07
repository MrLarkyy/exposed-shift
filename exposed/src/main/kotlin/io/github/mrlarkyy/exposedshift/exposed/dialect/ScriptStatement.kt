package io.github.mrlarkyy.exposedshift.exposed.dialect

/** One statement of a script: [start] is the offset of its first token in the script, [text] the statement without its `;`. */
internal class ScriptStatement(
    val start: Int,
    val text: String,
)
