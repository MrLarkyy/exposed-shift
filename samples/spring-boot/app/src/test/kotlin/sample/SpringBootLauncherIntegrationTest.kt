package sample

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestReporter
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val TIMEOUT_SECONDS = 120L

@Tag("integration")
class SpringBootLauncherIntegrationTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `the migrations in a Spring Boot executable jar are applied once through the real launcher`(reporter: TestReporter) {
        val url = "jdbc:h2:file:${directory.resolve("db").toAbsolutePath().toString().replace('\\', '/')}"

        val first = runBootJar(url)
        val firstLines = first.lines().associate { it.substringBefore('=') to it.substringAfter('=', "") }
        assertTrue(first.isNotEmpty() && firstLines.getValue("loader").startsWith("org.springframework.boot.loader"), first)
        assertEquals("1,2", firstLines["applied"], first)
        val source = Files.readString(Path.of(requiredProperty("exposedShift.sample.migration")))
        assertEquals(MigrationChecksum.ofText(source).toString(), firstLines["checksum.1"], first)
        assertEquals("ok", firstLines["afterClose"], first)
        reporter.publishEntry("loadMillis", firstLines["loadMillis"].orEmpty())

        val second = runBootJar(url)
        val secondLines = second.lines().associate { it.substringBefore('=') to it.substringAfter('=', "") }
        assertEquals("", secondLines["applied"], second)
        assertEquals(firstLines["checksum.1"], secondLines["checksum.1"], second)
        assertEquals(firstLines["checksum.2"], secondLines["checksum.2"], second)
        assertEquals("ok", secondLines["afterClose"], second)
    }

    private fun runBootJar(url: String): String {
        val java = Path.of(System.getProperty("java.home"), "bin", if (File.separatorChar == '\\') "java.exe" else "java")
        val output = Files.createTempFile(directory, "run", ".log")
        val process =
            ProcessBuilder(java.toString(), "-jar", requiredProperty("exposedShift.sample.bootJar"), url)
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start()
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail("the sample did not finish within $TIMEOUT_SECONDS seconds: ${Files.readString(output)}")
        }
        val text = Files.readString(output)
        assertEquals(0, process.exitValue(), text)
        return text.trim()
    }

    private fun requiredProperty(name: String): String = System.getProperty(name) ?: error("system property $name is not set")
}
