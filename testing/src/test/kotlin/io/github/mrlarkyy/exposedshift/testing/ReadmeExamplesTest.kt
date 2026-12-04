package io.github.mrlarkyy.exposedshift.testing

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReadmeExamplesTest {
    @Test
    fun `every kotlin block of the documents has a tested region and every region is shown`() {
        val root = ReadmeSupport.root()
        val blocks = documents(root).flatMap { ReadmeSupport.kotlinBlocks(root.relativize(it).toString(), ReadmeSupport.read(it)) }
        val regions = testSources(root).flatMap { ReadmeSupport.regions(root.relativize(it).toString(), ReadmeSupport.read(it)) }

        assertTrue(blocks.isNotEmpty(), "no Kotlin block found in the documents")
        assertTrue(regions.isNotEmpty(), "no readme region found in the test sources")
        val problems = ReadmeSupport.problems(blocks, regions)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun `kotlin and kt blocks are read and other languages are skipped`() {
        val markdown =
            lines(
                "text",
                "```kotlin",
                "val a = 1",
                "```",
                "```bash",
                "./gradlew build",
                "```",
                "```kt",
                "val b = 2",
                "```",
                "```",
                "plain",
                "```",
            )

        val blocks = ReadmeSupport.kotlinBlocks("doc.md", markdown)

        assertEquals(listOf("val a = 1", "val b = 2"), blocks.map { it.text })
        assertEquals("doc.md", blocks.first().file)
        assertTrue("line 2" in blocks.first().label, blocks.first().label)
    }

    @Test
    fun `tilde fences, other letter cases and words after the language are read`() {
        val markdown =
            lines(
                "~~~kotlin",
                "val a = 1",
                "~~~",
                "```Kotlin",
                "val b = 2",
                "```",
                "```KT",
                "val c = 3",
                "```",
                "```kotlin title=x",
                "val d = 4",
                "```",
                "```kotlin",
                "val e = 5",
                "```",
            )

        val blocks = ReadmeSupport.kotlinBlocks("doc.md", markdown)

        assertEquals(listOf("val a = 1", "val b = 2", "val c = 3", "val d = 4", "val e = 5"), blocks.map { it.text })
    }

    @Test
    fun `a tilde fence is not closed by backticks and a bash block with words is skipped`() {
        val markdown =
            lines("~~~kotlin", "val a = 1", "```", "val b = 2", "~~~", "```bash title=x", "ls", "```", "```kotlin", "val c = 3", "```")

        val blocks = ReadmeSupport.kotlinBlocks("doc.md", markdown)

        assertEquals(listOf("val a = 1\n```\nval b = 2", "val c = 3"), blocks.map { it.text })
    }

    @Test
    fun `a longer fence keeps shorter fences inside it as content`() {
        val markdown =
            lines(
                "````kotlin",
                "val a = \"\"\"",
                "```kotlin",
                "nested",
                "```",
                "\"\"\"",
                "````",
                "```kotlin",
                "val b = 2",
                "```",
            )

        val blocks = ReadmeSupport.kotlinBlocks("doc.md", markdown)

        assertEquals(2, blocks.size)
        assertTrue("nested" in blocks.first().text)
        assertEquals("val b = 2", blocks.last().text)
    }

    @Test
    fun `a block is dedented by its common indent and trailing space is dropped`() {
        val markdown = lines("```kotlin", "    val a =   ", "        1", "", "    val b = 2", "```")

        val text = ReadmeSupport.kotlinBlocks("doc.md", markdown).single().text

        assertEquals("val a =\n    1\n\nval b = 2", text)
    }

    @Test
    fun `a block that never closes fails naming the file and line`() {
        val error = assertFailsWith<IllegalStateException> { ReadmeSupport.kotlinBlocks("doc.md", lines("x", "```kotlin", "val a = 1")) }

        assertTrue("doc.md" in error.message.orEmpty() && "line 2" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `a region is cut between its markers and dedented`() {
        val source =
            lines(
                "fun test() {",
                "    §first",
                "    val a = 1",
                "        val b = 2",
                "    §end",
                "    §second-one",
                "    val c = 3",
                "    §end",
                "}",
            )

        val regions = ReadmeSupport.regions("Test.kt", source)

        assertEquals(listOf("region \"first\"", "region \"second-one\""), regions.map { it.label })
        assertEquals("val a = 1\n    val b = 2", regions.first().text)
        assertEquals("val c = 3", regions.last().text)
    }

    @Test
    fun `a region without an end fails naming the file, line and region`() {
        val error = assertFailsWith<IllegalStateException> { ReadmeSupport.regions("Test.kt", lines("a", "§open", "val a = 1")) }

        val message = error.message.orEmpty()
        assertTrue("Test.kt:2" in message && "\"open\"" in message, message)
    }

    @Test
    fun `an end without a start and a start inside a region fail`() {
        val orphan = assertFailsWith<IllegalStateException> { ReadmeSupport.regions("Test.kt", lines("a", "§end")) }
        val nested = assertFailsWith<IllegalStateException> { ReadmeSupport.regions("Test.kt", lines("§one", "§two", "§end", "§end")) }

        assertTrue("Test.kt:2" in orphan.message.orEmpty(), orphan.message)
        assertTrue("\"two\"" in nested.message.orEmpty() && "\"one\"" in nested.message.orEmpty(), nested.message)
    }

    @Test
    fun `a comment that is not a whole marker line is no region`() {
        val source = lines("val a = 1 // readme:x", "/* // readme:y */", "// readme:Upper", "// readme: spaced")

        assertTrue(ReadmeSupport.regions("Test.kt", source).isEmpty())
    }

    @Test
    fun `the comparison reports a block without region, a region without block and a duplicate`() {
        val blocks =
            ReadmeSupport.kotlinBlocks("README.md", lines("```kotlin", "val shown = 1", "```", "```kotlin", "val both = 2", "```"))
        val regions =
            ReadmeSupport.regions("A.kt", lines("§both", "val both = 2", "§end", "§hidden", "val hidden = 3", "§end")) +
                ReadmeSupport.regions("B.kt", lines("§both", "val both = 2", "§end"))

        val problems = ReadmeSupport.problems(blocks, regions)

        assertEquals(3, problems.size, problems.joinToString("\n"))
        assertTrue(problems.any { "region \"both\" is defined more than once" in it && "A.kt" in it && "B.kt" in it }, problems.toString())
        assertTrue(problems.any { it.startsWith("README.md") && "val shown = 1" in it }, problems.toString())
        assertTrue(problems.any { it.startsWith("A.kt") && "\"hidden\" is shown in no document" in it }, problems.toString())
    }

    @Test
    fun `matching blocks and regions report no problem`() {
        val blocks = ReadmeSupport.kotlinBlocks("README.md", lines("```kotlin", "    val a = 1", "```"))
        val regions = ReadmeSupport.regions("A.kt", lines("§a", "val a = 1", "§end"))

        assertEquals(emptyList(), ReadmeSupport.problems(blocks, regions))
    }

    private fun lines(vararg text: String): String = text.joinToString("\n") { it.replace("§", "// readme:") }

    private fun documents(root: Path): List<Path> = listOf(root.resolve("README.md")) + ReadmeSupport.docPages(root)

    private fun testSources(root: Path): List<Path> =
        listOf("exposed/src/test/kotlin", "testing/src/test/kotlin")
            .map { root.resolve(it) }
            .filter { Files.isDirectory(it) }
            .flatMap { directory ->
                Files.walk(directory).use { stream -> stream.filter { it.fileName.toString().endsWith(".kt") }.sorted().toList() }
            }
}
