package io.github.mrlarkyy.exposedshift.testing

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every relative link of the public documents names a file and a heading that exist, and the docs link each other. */
class DocsLinksTest {
    @Test
    fun `every relative link and anchor of the documents resolves`() {
        val root = ReadmeSupport.root()
        val problems =
            linkedFiles(root).flatMap { file ->
                ReadmeSupport.linkProblems(root.relativize(file).toString().replace('\\', '/'), ReadmeSupport.read(file)) { path ->
                    textOf(file.parent.resolve(path).normalize())
                }
            }

        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun `the readme links every docs page and the index links every other page`() {
        val root = ReadmeSupport.root()
        val pages = pages(root)
        assertTrue(pages.size >= 10, "expected the index and nine pages under docs/, found $pages")

        val fromReadme = targets(root, root.resolve("README.md"))
        val missingInReadme = pages.filterNot { it in fromReadme }
        assertTrue(missingInReadme.isEmpty(), "README.md does not link ${missingInReadme.joinToString()}")

        val index = "docs/README.md"
        val fromIndex = targets(root, root.resolve(index))
        val missingInIndex = pages.filterNot { it == index || it in fromIndex }
        assertTrue(missingInIndex.isEmpty(), "$index does not link ${missingInIndex.joinToString()}")
    }

    @Test
    fun `every docs page links back to the index`() {
        val root = ReadmeSupport.root()
        val withoutBackLink =
            pages(root).filterNot { it == "docs/README.md" }.filterNot { "docs/README.md" in targets(root, root.resolve(it)) }

        assertTrue(withoutBackLink.isEmpty(), "no link to docs/README.md in ${withoutBackLink.joinToString()}")
    }

    @Test
    fun `a slug is lower case, drops punctuation and backticks and turns spaces into hyphens`() {
        assertEquals("history-table", ReadmeSupport.slug("History table"))
        assertEquals("sqlite-and-h2", ReadmeSupport.slug("SQLite and H2"))
        assertEquals("recovering-with-repair", ReadmeSupport.slug("Recovering with `repair()`?"))
        assertEquals("a--b", ReadmeSupport.slug("A & B"))
        assertEquals("under_score-and-dash", ReadmeSupport.slug("Under_score-and dash"))
    }

    @Test
    fun `anchors come from headings outside code and a repeated heading gets a suffix`() {
        val markdown =
            listOf(
                "# Title",
                "## Setup",
                "```bash",
                "# not a heading",
                "```",
                "## Setup",
                "### `repair` again ###",
                "## Setup",
            ).joinToString("\n")

        assertEquals(setOf("title", "setup", "setup-1", "repair-again", "setup-2"), ReadmeSupport.anchors(markdown))
    }

    @Test
    fun `links skip code spans, fenced blocks and external targets`() {
        val markdown =
            listOf(
                "See [a](docs/a.md#top), [b](#here) and `[c](skipped.md)` and [d](https://example.org/x.md).",
                "```",
                "[e](skipped.md)",
                "```",
                "Mail [f](mailto:someone@example.org) and [g](b.md \"title\").",
            ).joinToString("\n")

        val links = ReadmeSupport.links(markdown)

        assertEquals(listOf("docs/a.md#top", "#here", "b.md"), links.map { it.target })
        assertEquals(listOf(1, 1, 5), links.map { it.line })
        assertEquals("docs/a.md", links.first().path)
        assertEquals("top", links.first().anchor)
        assertEquals("", links.last().anchor)
    }

    @Test
    fun `a link to a missing file is reported with its line`() {
        val problems = ReadmeSupport.linkProblems("doc.md", "text\n[x](gone.md)") { null }

        assertEquals(listOf("doc.md:2: gone.md points to a file that does not exist"), problems)
    }

    @Test
    fun `a link to a missing heading is reported and one to an existing heading is not`() {
        val other = "# Other\n\n## Part one\n"
        val markdown = "[ok](other.md#part-one) [bad](other.md#part-two) [file](data.txt#L3)"

        val problems = ReadmeSupport.linkProblems("doc.md", markdown) { if (it == "data.txt") "" else other }

        assertEquals(listOf("doc.md:1: other.md#part-two points to a heading that does not exist"), problems)
    }

    @Test
    fun `a link inside the same document is checked against its own headings`() {
        val markdown = "# Title\n\n[ok](#title) [bad](#nowhere)"

        val problems = ReadmeSupport.linkProblems("doc.md", markdown) { null }

        assertEquals(listOf("doc.md:3: #nowhere points to a heading that does not exist"), problems)
    }

    private fun pages(root: Path): List<String> = ReadmeSupport.docPages(root).map { relative(root, it) }

    private fun relative(
        root: Path,
        file: Path,
    ): String = root.relativize(file).toString().replace('\\', '/')

    private fun targets(
        root: Path,
        file: Path,
    ): Set<String> =
        ReadmeSupport
            .links(ReadmeSupport.read(file))
            .filter { it.path.isNotEmpty() }
            .map { root.relativize(file.parent.resolve(it.path).normalize()).toString().replace('\\', '/') }
            .toSet()

    private fun textOf(path: Path): String? =
        when {
            !Files.exists(path) -> null
            Files.isRegularFile(path) && path.fileName.toString().endsWith(".md") -> ReadmeSupport.read(path)
            else -> ""
        }

    private fun linkedFiles(root: Path): List<Path> {
        val fixed =
            listOf("README.md", "CONTRIBUTING.md", "CHANGELOG.md", "CODE_OF_CONDUCT.md", "SECURITY.md", ".github/PULL_REQUEST_TEMPLATE.md")
                .map(root::resolve)
        val templates = root.resolve(".github/ISSUE_TEMPLATE")
        val templateFiles =
            if (Files.isDirectory(templates)) {
                Files.list(templates).use { stream -> stream.filter(Files::isRegularFile).sorted().toList() }
            } else {
                emptyList()
            }
        return (fixed + templateFiles + ReadmeSupport.docPages(root)).filter(Files::isRegularFile)
    }
}
