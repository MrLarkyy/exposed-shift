package io.github.mrlarkyy.exposedshift.exposed.dialect

import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Duration
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

class MysqlStatementSplitterFuzzTest {
    private val marks = listOf(";", "//", "$$", "'", "\"", "`", "\\", "#", "-- ", "--", "/*", "*/", "/*!")
    private val breaks = listOf("\n", "\r\n", "\r", " ", "  ", "\t")
    private val words = listOf("DELIMITER ", "delimiter", "DELIMITER //\n", "DELIMITER ;\n", "BEGIN", "END", "SELECT", "1")
    private val tokens = marks + breaks + words
    private val plainTokens = marks + breaks + words.filterNot { it.contains("delimiter", ignoreCase = true) }

    private fun script(
        random: Random,
        pool: List<String>,
    ): String {
        val out = StringBuilder()
        repeat(random.nextInt(0, 40)) { out.append(pool[random.nextInt(pool.size)]) }
        return out.toString()
    }

    @Test
    fun `random scripts split in order, fail only with a located error and finish in time`() {
        assertTimeoutPreemptively(Duration.ofSeconds(60)) {
            var compared = 0
            for (seed in 1L..SCRIPTS) {
                val text = script(Random(seed), if (seed % 2 == 0L) plainTokens else tokens)
                val lines = ScriptLines.lineOf(text, text.length)
                val pieces =
                    try {
                        MysqlStatementSplitter.scan(text)
                    } catch (error: ScriptSyntaxException) {
                        assertTrue(error.line in 1..lines, "seed $seed line ${error.line} of $lines")
                        continue
                    }
                var previous = -1
                for (piece in pieces) {
                    assertTrue(piece.start > previous, "seed $seed: offsets increase")
                    assertTrue(text.startsWith(piece.text, piece.start), "seed $seed: the piece is the script text at its offset")
                    previous = piece.start
                }
                if (!text.contains("delimiter", ignoreCase = true)) {
                    compared++
                    val same = legacyScan(text) == pieces.map { it.start to it.text }
                    assertTrue(same, "seed $seed: a file without DELIMITER splits as before")
                }
            }
            assertTrue(compared * 5 >= SCRIPTS, "the oracle compared only $compared of $SCRIPTS scripts")
        }
    }

    // The splitter as it was before DELIMITER was understood: the oracle for scripts that never mention the command.
    private fun legacyScan(script: String): List<Pair<Int, String>> {
        val statements = ArrayList<Pair<Int, String>>()
        var start = -1
        var i = 0
        val n = script.length
        while (i < n) {
            val c = script[i]
            when {
                c.isWhitespace() -> {
                    i++
                }

                c == '#' || (script.startsWith("--", i) && (i + 2 >= n || script[i + 2].isWhitespace())) -> {
                    i = script.indexOf('\n', i).let { if (it < 0) n else it + 1 }
                }

                script.startsWith("/*", i) -> {
                    val executable = script.startsWith("/*!", i) || script.startsWith("/*M!", i)
                    if (start < 0 && executable) start = i
                    // The one intended difference: quotes inside an executable comment hide a star slash.
                    i = if (executable) legacyExecutableEnd(script, i) else script.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                }

                c == ';' -> {
                    if (start >= 0) statements.add(start to script.substring(start, i).trimEnd())
                    start = -1
                    i++
                }

                else -> {
                    if (start < 0) start = i
                    i = if (c == '\'' || c == '"' || c == '`') legacySkipQuoted(script, i, c) else i + 1
                }
            }
        }
        if (start >= 0) statements.add(start to script.substring(start, n).trimEnd())
        return statements
    }

    private fun legacyExecutableEnd(
        script: String,
        from: Int,
    ): Int {
        var j = from + 2
        while (j < script.length) {
            val c = script[j]
            j =
                when {
                    script.startsWith("*/", j) -> return j + 2
                    c == '\'' || c == '"' || c == '`' -> legacySkipQuoted(script, j, c)
                    else -> j + 1
                }
        }
        return script.length
    }

    private fun legacySkipQuoted(
        script: String,
        from: Int,
        quote: Char,
    ): Int {
        var i = from + 1
        while (i < script.length) {
            val c = script[i]
            if (c == '\\' && quote != '`') {
                i += 2
            } else if (c == quote) {
                if (i + 1 < script.length && script[i + 1] == quote) i += 2 else return i + 1
            } else {
                i++
            }
        }
        return script.length
    }

    private companion object {
        const val SCRIPTS = 5_000L
    }
}
