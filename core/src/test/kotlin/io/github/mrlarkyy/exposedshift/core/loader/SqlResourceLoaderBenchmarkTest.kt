package io.github.mrlarkyy.exposedshift.core.loader

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestReporter
import java.net.URL
import java.net.URLClassLoader
import java.net.URLConnection
import java.net.URLStreamHandler
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Enumeration
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Tag("benchmark")
class SqlResourceLoaderBenchmarkTest {
    private val directoryBudget = 4.seconds
    private val jarBudget = 250.milliseconds
    private val nestedJarBudget = 100.milliseconds
    private val count = 2_000
    private val content = "INSERT INTO t VALUES (1, 'some text');\n".repeat(26)

    private class Timing(
        val best: Duration,
        val samples: List<Duration>,
        val warmUp: Duration,
    )

    private fun timeBest(
        expected: Int,
        passes: Int = 5,
        load: () -> Int,
    ): Timing {
        var warmUpSize = 0
        val warmUp = measureTime { warmUpSize = load() }
        assertEquals(expected, warmUpSize, "warm-up pass")
        val samples =
            List(passes) {
                var size = 0
                val elapsed = measureTime { size = load() }
                assertEquals(expected, size)
                elapsed
            }
        return Timing(samples.min(), samples, warmUp)
    }

    private fun assertWithinBudget(
        timing: Timing,
        budget: Duration,
        reporter: TestReporter,
    ) {
        reporter.publishEntry("warmUp", timing.warmUp.toString())
        reporter.publishEntry("samples", timing.samples.joinToString())
        reporter.publishEntry("best", timing.best.toString())
        assertTrue(timing.best < budget, "best ${timing.best} of ${timing.samples}, budget $budget")
    }

    private fun withTemp(block: (Path) -> Unit) {
        val temp = Files.createTempDirectory("shift-loader-bench")
        try {
            block(temp)
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `loads 2000 files of 1 KiB from a directory within budget`(reporter: TestReporter) {
        withTemp { temp ->
            val directory = temp.resolve("db/bench").createDirectories()
            for (index in 1..count) directory.resolve("V${index}__step.sql").writeText(content)
            URLClassLoader(arrayOf(temp.toUri().toURL()), null).use { classLoader ->
                assertWithinBudget(timeBest(count) { SqlResourceLoader(classLoader).load("db/bench").size }, directoryBudget, reporter)
            }
        }
    }

    @Test
    fun `loads 2000 files of 1 KiB from a jar within budget`(reporter: TestReporter) {
        withTemp { temp ->
            val jar = temp.resolve("bench.jar")
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry("db/bench/"))
                out.closeEntry()
                for (index in 1..count) {
                    out.putNextEntry(JarEntry("db/bench/V${index}__step.sql"))
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.closeEntry()
                }
            }
            URLClassLoader(arrayOf(jar.toUri().toURL()), null).use { classLoader ->
                assertWithinBudget(timeBest(count) { SqlResourceLoader(classLoader).load("db/bench").size }, jarBudget, reporter)
            }
        }
    }

    @Test
    fun `loads 1000 files of 1 KiB from a nested Boot jar within budget`(reporter: TestReporter) {
        withTemp { temp ->
            val jar = temp.resolve("boot.jar")
            val nestedCount = 1_000
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                for (directory in listOf("BOOT-INF/", "BOOT-INF/classes/", "BOOT-INF/classes/db/", "BOOT-INF/classes/db/bench/")) {
                    out.putNextEntry(JarEntry(directory))
                    out.closeEntry()
                }
                for (index in 1..nestedCount) {
                    out.putNextEntry(JarEntry("BOOT-INF/classes/db/bench/V${index}__step.sql"))
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.closeEntry()
                }
            }
            val handler =
                object : URLStreamHandler() {
                    override fun openConnection(url: URL): URLConnection = throw UnsupportedOperationException("not opened")

                    override fun parseURL(
                        url: URL,
                        spec: String,
                        start: Int,
                        limit: Int,
                    ) {
                        setURL(url, "jar", null, -1, null, null, spec.substring(start, limit), null, null)
                    }
                }
            val url = URL(null, "jar:${jar.toUri()}!/BOOT-INF/classes!/db/bench", handler)
            val classLoader =
                object : ClassLoader(null) {
                    override fun getResources(name: String): Enumeration<URL> = Collections.enumeration(listOf(url))
                }
            assertWithinBudget(timeBest(nestedCount) { SqlResourceLoader(classLoader).load("db/bench").size }, nestedJarBudget, reporter)
        }
    }
}
