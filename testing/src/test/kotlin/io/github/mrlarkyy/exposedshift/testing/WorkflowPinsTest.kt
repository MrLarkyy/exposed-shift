package io.github.mrlarkyy.exposedshift.testing

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every third-party action in the workflows is pinned to a full commit SHA with the release in a comment. */
class WorkflowPinsTest {
    private val sha = "3d3c42e5aac5ba805825da76410c181273ba90b1"

    @Test
    fun `every action in the workflows is pinned to a commit`() {
        val root = ReadmeSupport.root()
        val files =
            Files.list(root.resolve(".github/workflows")).use { stream ->
                stream.filter { it.fileName.toString().let { name -> name.endsWith(".yml") || name.endsWith(".yaml") } }.sorted().toList()
            }
        assertTrue(files.isNotEmpty(), "no workflow files found under $root")

        val problems =
            files.flatMap { file ->
                ReadmeSupport.read(file).lines().flatMapIndexed { index, line ->
                    problem(line)?.let { listOf("${file.fileName}:${index + 1}: $it") } ?: emptyList()
                }
            }

        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun `a pinned action with a release comment is accepted`() {
        assertEquals(null, problem("      - uses: actions/checkout@$sha # v7.0.1"))
    }

    @Test
    fun `a pinned action in a sub path is accepted`() {
        assertEquals(null, problem("        uses: gradle/actions/setup-gradle@$sha # v6.4.1"))
    }

    @Test
    fun `a quoted pinned action is accepted`() {
        assertEquals(null, problem("      - uses: \"actions/checkout@$sha\" # v7.0.1"))
    }

    @Test
    fun `a tag reference is refused`() {
        assertTrue(problem("      - uses: actions/checkout@v7") != null)
    }

    @Test
    fun `a branch reference is refused`() {
        assertTrue(problem("      - uses: actions/checkout@main") != null)
    }

    @Test
    fun `a short sha is refused`() {
        assertTrue(problem("      - uses: actions/checkout@3d3c42e # v7.0.1") != null)
    }

    @Test
    fun `an uppercase sha is refused`() {
        assertTrue(problem("      - uses: actions/checkout@${sha.uppercase()} # v7.0.1") != null)
    }

    @Test
    fun `a sha without a release comment is refused`() {
        assertTrue(problem("      - uses: actions/checkout@$sha") != null)
    }

    @Test
    fun `a local action and a container image are ignored`() {
        assertEquals(null, problem("      - uses: ./.github/actions/local"))
        assertEquals(null, problem("      - uses: docker://alpine:3.20"))
    }

    @Test
    fun `a line without uses is ignored`() {
        assertEquals(null, problem("        run: echo uses: actions/checkout@v7"))
    }

    @Test
    fun `a uses key with the value on the next line is refused`() {
        assertTrue(problem("      - uses:") != null)
        assertTrue(problem("      - uses: # v7.0.1") != null)
    }

    @Test
    fun `a flow mapping uses is refused`() {
        assertTrue(problem("      - { uses: actions/checkout@v7 }") != null)
        assertTrue(problem("      - { name: x, uses: actions/checkout@$sha }") != null)
    }

    @Test
    fun `a quoted uses key is refused`() {
        assertTrue(problem("      \"uses\": actions/checkout@v7") != null)
        assertTrue(problem("      - 'uses': actions/checkout@v7") != null)
    }

    @Test
    fun `a uses key with a space before the colon is refused`() {
        assertTrue(problem("      - uses : actions/checkout@v7") != null)
    }

    private fun problem(line: String): String? {
        val match = usesLine.matchEntire(line)
        if (match == null) {
            return if (usesKey.containsMatchIn(line)) "'uses' is not in the form 'uses: <owner/repo@sha> # v1.2.3'" else null
        }
        val value = match.groupValues[1].trim().trim('"', '\'')
        if (value.startsWith("./") || value.startsWith("docker://")) return null
        val comment = match.groupValues[2]
        return when {
            !pinned.matches(value) -> "'$value' is not pinned to a full commit SHA"
            !release.containsMatchIn(comment) -> "'$value' has no release comment such as '# v1.2.3'"
            else -> null
        }
    }

    private companion object {
        val usesLine = Regex("""\s*(?:-\s+)?uses:\s*("[^"]*"|'[^']*'|[^\s#]+)\s*(#.*)?""")
        val usesKey = Regex("""^\s*(?:-\s+)?["']?uses["']?\s*:|[{,]\s*["']?uses["']?\s*:""")
        val pinned = Regex(""".+@[0-9a-f]{40}""")
        val release = Regex("""#\s*v\d""")
    }
}
