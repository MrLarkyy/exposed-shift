package io.github.mrlarkyy.exposedshift.exposed.dialect

/**
 * Attached as a suppressed exception to the failure of one statement of a script that was run statement by statement,
 * so the runner can name the line of that statement. [offset] is the position of its first token in the script.
 */
internal class FailingStatement(
    val offset: Int,
) : RuntimeException("The statement that failed starts at offset $offset of the script", null, false, false)
