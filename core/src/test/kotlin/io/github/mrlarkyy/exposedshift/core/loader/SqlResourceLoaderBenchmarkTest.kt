package io.github.mrlarkyy.exposedshift.core.loader

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestReporter
import java.lang.management.ManagementFactory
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
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * Guards the loader against a performance regression of roughly an order of magnitude.
 *
 * Each case does one untimed warm-up pass and then five timed passes; the best pass counts, because a slow pass
 * is noise from the machine and a slow best pass is a slower loader.
 *
 * The directory case is judged by the CPU time of the test thread (`ThreadMXBean.currentThreadCpuTime`, user plus
 * kernel), not by wall time: the loader runs on the calling thread only, and with 2000 small files its wall time
 * grows 10 to 30 times when other processes, for example a parallel Gradle build, take the cores, while its CPU time
 * stays close to the idle value. Where the JVM cannot measure thread CPU time the wall time is used instead. The
 * wall time of every case is published next to the judged time. The best CPU time of the directory case was 234 to
 * 391 ms in 30 runs, idle and with 12 and 24 busy threads on a 24-core machine (its wall time went from 0.5 s to 13 s),
 * so the budget of 1 s leaves a factor of 2.5 above the worst run, and a loader ten times slower, about 3 s, fails.
 * The CPU clock ticks every 15.6 ms on Windows, which is why a budget is not set tighter.
 *
 * The jar cases are short and spend their time in memory, so they are judged by wall time with budgets of 250 ms
 * and 100 ms.
 */
@Tag("benchmark")
class SqlResourceLoaderBenchmarkTest {
    private val directoryBudget = 1.seconds
    private val jarBudget = 250.milliseconds
    private val nestedJarBudget = 100.milliseconds
    private val count = 2_000
    private val content = "INSERT INTO t VALUES (1, 'some text');\n".repeat(26)
    private val threads = ManagementFactory.getThreadMXBean()
    private val cpuTimeSupported = threads.isCurrentThreadCpuTimeSupported

    private class Pass(
        val wall: Duration,
        val judged: Duration,
    )

    private class Timing(
        val metric: String,
        val best: Duration,
        val samples: List<Duration>,
        val warmUp: Duration,
        val wallSamples: List<Duration>,
    )

    private fun timePass(
        cpu: Boolean,
        expected: Int,
        load: () -> Int,
    ): Pass {
        val useCpu = cpu && cpuTimeSupported
        val cpuStart = if (useCpu) threads.currentThreadCpuTime else 0L
        var size = 0
        val wall = measureTime { size = load() }
        val judged = if (useCpu) (threads.currentThreadCpuTime - cpuStart).nanoseconds else wall
        assertEquals(expected, size)
        return Pass(wall, judged)
    }

    private fun timeBest(
        expected: Int,
        cpu: Boolean = false,
        passes: Int = 5,
        load: () -> Int,
    ): Timing {
        val warmUp = timePass(cpu, expected, load)
        val samples = List(passes) { timePass(cpu, expected, load) }
        val metric = if (cpu && cpuTimeSupported) "thread CPU time" else "wall time"
        return Timing(metric, samples.minOf { it.judged }, samples.map { it.judged }, warmUp.judged, samples.map { it.wall })
    }

    private fun assertWithinBudget(
        timing: Timing,
        budget: Duration,
        reporter: TestReporter,
    ) {
        reporter.publishEntry("metric", timing.metric)
        reporter.publishEntry("warmUp", timing.warmUp.toString())
        reporter.publishEntry("samples", timing.samples.joinToString())
        reporter.publishEntry("best", timing.best.toString())
        reporter.publishEntry("wallSamples", timing.wallSamples.joinToString())
        reporter.publishEntry("wallBest", timing.wallSamples.min().toString())
        assertTrue(timing.best < budget, "best ${timing.best} (${timing.metric}) of ${timing.samples}, budget $budget")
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
                val timing = timeBest(count, cpu = true) { SqlResourceLoader(classLoader).load("db/bench").size }
                assertWithinBudget(timing, directoryBudget, reporter)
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
