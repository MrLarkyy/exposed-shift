package io.github.mrlarkyy.exposedshift.testing

import java.nio.file.Files
import java.nio.file.Path

/**
 * Finds the repository documents and cuts the Kotlin examples out of them and out of the tests that run them.
 *
 * A document shows an example in a fenced ```kotlin block. A test marks the same code between `// readme:<name>`
 * and `// readme:end`. Both are compared as text after the common indent is removed.
 */
internal object ReadmeSupport {
    /** One example: where [text] was found, the [label] to name it in a failure and the dedented [text]. */
    data class Snippet(
        val file: String,
        val label: String,
        val text: String,
    )

    private val fence = Regex("^\\s*(`{3,}|~{3,})(.*)$")
    private val regionStart = Regex("^\\s*// readme:([a-z0-9]+(?:-[a-z0-9]+)*)\\s*$")
    private val regionEnd = Regex("^\\s*// readme:end\\s*$")
    private val whitespace = Regex("\\s+")
    private val kotlinInfo = setOf("kotlin", "kt")

    fun findReadme(): Path {
        var directory: Path? = Path.of("").toAbsolutePath()
        while (directory != null) {
            val candidate = directory.resolve("README.md")
            if (Files.exists(candidate)) return candidate
            directory = directory.parent
        }
        error("README.md not found above ${Path.of("").toAbsolutePath()}")
    }

    fun root(): Path = findReadme().parent

    /** Every Markdown page under `docs/`, in subfolders too, in a stable order. */
    fun docPages(root: Path): List<Path> {
        val docs = root.resolve("docs")
        if (!Files.isDirectory(docs)) return emptyList()
        return Files.walk(docs).use { stream ->
            stream
                .filter { it.fileName.toString().endsWith(".md") }
                .sorted()
                .toList()
        }
    }

    fun read(path: Path): String = Files.readString(path).replace("\r\n", "\n")

    /** The Kotlin fenced blocks of [markdown], labelled by their first line. A block that never closes fails. */
    fun kotlinBlocks(
        file: String,
        markdown: String,
    ): List<Snippet> {
        val blocks = mutableListOf<Snippet>()
        var open: String? = null
        var kotlin = false
        var startLine = 0
        val body = mutableListOf<String>()
        markdown.lines().forEachIndexed { index, line ->
            val match = fence.matchEntire(line)?.takeIf { opensOrCloses(it) }
            val current = open
            if (current == null) {
                if (match != null) {
                    open = match.groupValues[1]
                    kotlin = language(match.groupValues[2]) in kotlinInfo
                    startLine = index + 1
                    body.clear()
                }
            } else if (match != null &&
                match.groupValues[2].isBlank() &&
                match.groupValues[1][0] == current[0] &&
                match.groupValues[1].length >= current.length
            ) {
                if (kotlin) {
                    val text = dedent(body)
                    blocks += Snippet(file, "block at line $startLine \"${firstLine(text)}\"", text)
                }
                open = null
            } else {
                body += line
            }
        }
        check(open == null) { "$file: the code block opened at line $startLine is never closed" }
        return blocks
    }

    /** The `// readme:<name>` regions of [source]. A start without end, an end without start or a nested start fails. */
    fun regions(
        file: String,
        source: String,
    ): List<Snippet> {
        val regions = mutableListOf<Snippet>()
        var name: String? = null
        var startLine = 0
        val body = mutableListOf<String>()
        source.lines().forEachIndexed { index, line ->
            val start = regionStart.matchEntire(line)
            val current = name
            if (regionEnd.matches(line)) {
                check(current != null) { "$file:${index + 1}: // readme:end without a start" }
                regions += Snippet(file, "region \"$current\"", dedent(body))
                name = null
            } else if (start != null) {
                check(current == null) { "$file:${index + 1}: region \"${start.groupValues[1]}\" starts inside \"$current\"" }
                name = start.groupValues[1]
                startLine = index + 1
                body.clear()
            } else if (current != null) {
                body += line
            }
        }
        check(name == null) { "$file:$startLine: region \"$name\" has no // readme:end" }
        return regions
    }

    /** Every mismatch between the document [blocks] and the test [regions], empty when each side has its partner. */
    fun problems(
        blocks: List<Snippet>,
        regions: List<Snippet>,
    ): List<String> {
        val found = mutableListOf<String>()
        regions.groupBy { it.label }.filterValues { it.size > 1 }.forEach { (label, same) ->
            found += "$label is defined more than once: ${same.joinToString { it.file }}"
        }
        val regionTexts = regions.map { it.text }.toSet()
        val blockTexts = blocks.map { it.text }.toSet()
        blocks.filter { it.text !in regionTexts }.forEach {
            found += "${it.file}: ${it.label} has no test region with the same code"
        }
        regions.filter { it.text !in blockTexts }.forEach {
            found += "${it.file}: ${it.label} is shown in no document"
        }
        return found
    }

    /** A backtick fence cannot carry a backtick in its info string, so ```` ```x``` ```` is inline code. */
    private fun opensOrCloses(match: MatchResult): Boolean = match.groupValues[1][0] != '`' || '`' !in match.groupValues[2]

    /** The language is the first word of the info string, compared in lower case: `Kotlin title=x` is Kotlin. */
    private fun language(info: String): String {
        val words = info.trim().split(whitespace, limit = 2)
        return words.first().lowercase()
    }

    private fun firstLine(text: String): String {
        val first = text.lineSequence().firstOrNull().orEmpty()
        return first.trim().take(60)
    }

    private fun dedent(lines: List<String>): String {
        val indent =
            lines
                .filter { it.isNotBlank() }
                .minOfOrNull { line -> line.takeWhile { it == ' ' || it == '\t' }.length } ?: 0
        val text = lines.joinToString("\n") { if (it.isBlank()) "" else it.drop(indent).trimEnd() }
        return text.trimEnd('\n')
    }
}
