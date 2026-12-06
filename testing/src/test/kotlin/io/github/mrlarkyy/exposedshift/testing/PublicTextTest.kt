package io.github.mrlarkyy.exposedshift.testing

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The public documents name no issue key, no absolute local path and no private working directory. */
class PublicTextTest {
    private val patterns =
        mapOf(
            "an issue key" to Regex("\\bSHIFT-\\d+\\b"),
            "a Windows drive path" to Regex("\\b[A-Za-z]:[\\\\/]"),
            "a Unix home path" to Regex("(?<![\\w.-])/(?:home|Users)/"),
            "a Git Bash drive path" to Regex("(?<![\\w.-])/[a-z]/(?:Users|Documents|IdeaProjects)/"),
            "a private working directory" to Regex("\\.journal"),
        )

    @Test
    fun `the public documents hold no issue key, local path or private directory`() {
        val root = ReadmeSupport.root()
        val documents = documents(root)
        assertTrue(documents.size >= 3, "expected README.md, CHANGELOG.md and CONTRIBUTING.md, found $documents")

        val hits =
            documents.flatMap { document ->
                findings(root.relativize(document).toString(), ReadmeSupport.read(document))
            }

        assertTrue(hits.isEmpty(), hits.joinToString("\n"))
    }

    @Test
    fun `an issue key is found`() {
        assertEquals(1, findings("doc.md", "fixed in SHIFT-25 today").size)
    }

    @Test
    fun `a word that only contains the key letters is not an issue key`() {
        assertTrue(findings("doc.md", "MYSHIFT-25 and SHIFT-x and SHIFT-").isEmpty())
    }

    @Test
    fun `a Windows path is found`() {
        assertEquals(1, findings("doc.md", "see C:\\Users\\name\\project").size)
    }

    @Test
    fun `a drive path with forward slashes and a Git Bash drive path are found`() {
        assertEquals(1, findings("doc.md", "see D:/x/project").size)
        assertEquals(1, findings("doc.md", "see /c/Users/name/project").size)
    }

    @Test
    fun `a url with a scheme is not a drive path`() {
        assertTrue(findings("doc.md", "https://example.org/a and a/b/Users/c").isEmpty())
    }

    @Test
    fun `a Unix home path is found`() {
        assertEquals(1, findings("doc.md", "see /home/name/project").size)
        assertEquals(1, findings("doc.md", "see /Users/name/project").size)
    }

    @Test
    fun `a url path with a users segment inside a word is not a local path`() {
        assertTrue(findings("doc.md", "https://example.org/api/Users/list").isEmpty())
    }

    @Test
    fun `the private working directory is found`() {
        assertEquals(1, findings("doc.md", "notes in .journal/plans").size)
    }

    @Test
    fun `a finding names the file, the line and the kind`() {
        val hit = findings("docs/a.md", "one\ntwo SHIFT-7").single()

        assertEquals("docs/a.md:2: an issue key", hit)
    }

    private fun findings(
        file: String,
        text: String,
    ): List<String> =
        text.lines().flatMapIndexed { index, line ->
            patterns.filterValues { it.containsMatchIn(line) }.keys.map { "$file:${index + 1}: $it" }
        }

    @Test
    fun `the community files and the main sources are listed and exist`() {
        val root = ReadmeSupport.root()
        val names = communityFiles(root).map { root.relativize(it).toString().replace('\\', '/') }

        listOf("CODE_OF_CONDUCT.md", "SECURITY.md", ".github/PULL_REQUEST_TEMPLATE.md").forEach {
            assertTrue(it in names, "$it is not among the community files $names")
        }
        assertTrue(names.count { it.startsWith(".github/ISSUE_TEMPLATE/") } >= 2, "expected the issue templates in $names")
        assertTrue(names.all { Files.isRegularFile(root.resolve(it)) }, "a listed community file is missing: $names")
        listOf("core", "exposed", "testing").forEach { module ->
            assertTrue(mainSources(root).any { it.startsWith(root.resolve("$module/src/main/kotlin")) }, "no main source of $module")
        }
    }

    @Test
    fun `the community files and the main sources hold no issue key, local path or private directory`() {
        val root = ReadmeSupport.root()
        val files = communityFiles(root) + mainSources(root)
        assertTrue(files.size >= 20, "expected the community files and the main sources, found ${files.size} files")

        val hits = files.flatMap { findings(root.relativize(it).toString().replace('\\', '/'), ReadmeSupport.read(it)) }

        assertTrue(hits.isEmpty(), hits.joinToString("\n"))
    }

    private fun communityFiles(root: Path): List<Path> {
        val templates = root.resolve(".github/ISSUE_TEMPLATE")
        val templateFiles =
            if (Files.isDirectory(templates)) {
                Files.list(templates).use { stream -> stream.filter(Files::isRegularFile).sorted().toList() }
            } else {
                emptyList()
            }
        val fixed = listOf("CODE_OF_CONDUCT.md", "SECURITY.md", ".github/PULL_REQUEST_TEMPLATE.md").map(root::resolve)
        return fixed.filter(Files::exists) + templateFiles
    }

    private fun mainSources(root: Path): List<Path> =
        listOf("core", "exposed", "testing")
            .map { root.resolve("$it/src/main/kotlin") }
            .filter(Files::isDirectory)
            .flatMap { directory ->
                Files.walk(directory).use { stream -> stream.filter { it.fileName.toString().endsWith(".kt") }.sorted().toList() }
            }

    @Test
    fun `the benchmark budget files are among the public documents`() {
        val root = ReadmeSupport.root()
        val names = documents(root).map { root.relativize(it).toString().replace('\\', '/') }

        assertTrue("core/src/jmh/budgets.json" in names, "found $names")
        assertTrue("exposed/src/jmh/budgets.json" in names, "found $names")
    }

    private fun documents(root: Path): List<Path> =
        (listOf("README.md", "CHANGELOG.md", "CONTRIBUTING.md") + budgetFiles).map(root::resolve).filter(Files::exists) +
            ReadmeSupport.docPages(root)

    private val budgetFiles = listOf("core/src/jmh/budgets.json", "exposed/src/jmh/budgets.json")
}
