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

    /** One relative link of a document: the [line] it is on and its [target] as written, `path#anchor`. */
    data class Link(
        val line: Int,
        val target: String,
    ) {
        /** The part before `#`, empty for a link inside the same document. */
        val path: String get() = target.substringBefore('#')

        /** The part after `#`, empty when there is none. */
        val anchor: String get() = if ('#' in target) target.substringAfter('#') else ""
    }

    private val headingLine = Regex("^ {0,3}#{1,6}\\s+(.*?)(?:\\s+#+)?\\s*$")
    private val codeSpan = Regex("(`+)(.+?)\\1")
    private val markdownLink = Regex("\\]\\(\\s*<?([^)\\s>]+)>?(?:\\s+\"[^\"]*\")?\\s*\\)")
    private val externalTarget = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val slugDropped = Regex("[^\\p{L}\\p{N}_\\- ]")

    /** The GitHub anchor of a heading: lower case, punctuation removed, each space a hyphen. */
    fun slug(heading: String): String {
        val letters = heading.trim().lowercase().replace(slugDropped, "")
        return letters.replace(' ', '-')
    }

    /** The anchors of the headings of [markdown] outside code fences, a repeated heading getting `-1`, `-2`. */
    fun anchors(markdown: String): Set<String> {
        val seen = mutableMapOf<String, Int>()
        val anchors = linkedSetOf<String>()
        linesOutsideFences(markdown).forEach { (_, line) ->
            val heading = headingLine.matchEntire(line)?.groupValues?.get(1) ?: return@forEach
            val base = slug(heading.replace("`", ""))
            val count = (seen[base] ?: 0) + 1
            seen[base] = count
            anchors += if (count == 1) base else "$base-${count - 1}"
        }
        return anchors
    }

    /** The inline links of [markdown] that point to a file of the repository: not in code, not `http`, `mailto`, etc. */
    fun links(markdown: String): List<Link> =
        linesOutsideFences(markdown).flatMap { (number, line) ->
            markdownLink
                .findAll(codeSpan.replace(line, ""))
                .map { it.groupValues[1] }
                .filterNot { externalTarget.containsMatchIn(it) }
                .map { Link(number, it) }
                .toList()
        }

    /**
     * Every link of [markdown] whose file or heading does not exist. [lookup] gets the path of a link as written
     * and returns the text of the Markdown file it names, an empty text for any other existing file, or `null` when
     * nothing exists there; a link without a path is checked against [markdown] itself.
     */
    fun linkProblems(
        label: String,
        markdown: String,
        lookup: (String) -> String?,
    ): List<String> =
        links(markdown).mapNotNull { link ->
            val text = if (link.path.isEmpty()) markdown else lookup(link.path)
            val checksAnchor = link.anchor.isNotEmpty() && (link.path.isEmpty() || link.path.endsWith(".md"))
            if (text == null) {
                "$label:${link.line}: ${link.target} points to a file that does not exist"
            } else if (checksAnchor && link.anchor.lowercase() !in anchors(text)) {
                "$label:${link.line}: ${link.target} points to a heading that does not exist"
            } else {
                null
            }
        }

    /** The lines outside code fences, each with its number starting at 1. */
    private fun linesOutsideFences(markdown: String): List<Pair<Int, String>> {
        val kept = mutableListOf<Pair<Int, String>>()
        var open: String? = null
        markdown.lines().forEachIndexed { index, line ->
            val match = fence.matchEntire(line)?.takeIf { opensOrCloses(it) }
            val current = open
            if (current == null) {
                if (match != null) open = match.groupValues[1] else kept += (index + 1) to line
            } else if (match != null &&
                match.groupValues[2].isBlank() &&
                match.groupValues[1][0] == current[0] &&
                match.groupValues[1].length >= current.length
            ) {
                open = null
            }
        }
        return kept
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
