package io.github.mrlarkyy.exposedshift.exposed.dialect

/**
 * A MySQL or MariaDB script that cannot be split: a malformed `DELIMITER` command, a string or comment that is never
 * closed, or more pieces than the splitter accepts. [line] is the 1-based line of the script the problem starts at,
 * and the message begins with it.
 */
internal class ScriptSyntaxException(
    val line: Int,
    detail: String,
) : IllegalArgumentException("line $line: $detail")
