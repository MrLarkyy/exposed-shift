package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Enumeration
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NestedJarLoaderTest {
    private val temp: Path = Files.createTempDirectory("shift nested loader")

    @AfterTest
    fun cleanUp() {
        temp.toFile().deleteRecursively()
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    private fun bootJar(
        files: Map<String, ByteArray>,
        directoryEntry: Boolean = true,
        name: String = "app.jar",
    ): Path {
        val path = temp.resolve(name)
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            if (directoryEntry) {
                for (directory in listOf("BOOT-INF/", "BOOT-INF/classes/", "BOOT-INF/classes/db/", "BOOT-INF/classes/db/mig/")) {
                    out.putNextEntry(JarEntry(directory))
                    out.closeEntry()
                }
            }
            for ((entryName, content) in files) {
                out.putNextEntry(JarEntry(entryName))
                out.write(content)
                out.closeEntry()
            }
        }
        return path
    }

    private fun migrations(vararg files: Pair<String, String>): Map<String, ByteArray> =
        files.associate { (name, sql) -> "BOOT-INF/classes/db/mig/$name" to bytes(sql) }

    private val rawHandler =
        object : URLStreamHandler() {
            override fun openConnection(url: URL): URLConnection = throw UnsupportedOperationException("not opened by the loader")

            override fun parseURL(
                url: URL,
                spec: String,
                start: Int,
                limit: Int,
            ) {
                setURL(url, "jar", null, -1, null, null, spec.substring(start, limit), null, null)
            }
        }

    private fun legacyUrl(
        jar: Path,
        directory: String = "BOOT-INF/classes",
        location: String = "db/mig",
    ): URL = URL(null, "jar:${jar.toUri()}!/$directory!/$location", rawHandler)

    private fun nestedUrl(
        jar: Path,
        directory: String = "BOOT-INF/classes",
        location: String = "db/mig",
    ): URL = URL(null, "jar:nested:${jar.toUri().rawPath}/!$directory/!/$location", rawHandler)

    private fun loaderOf(
        url: URL,
        limits: SqlResourceLimits = SqlResourceLimits.DEFAULT,
    ): SqlResourceLoader {
        val classLoader =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> = Collections.enumeration(listOf(url))
            }
        return SqlResourceLoader(classLoader, limits)
    }

    private fun assertRejected(
        vararg fragments: String,
        block: () -> Unit,
    ) {
        val message = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()
        for (fragment in fragments) assertTrue(fragment in message, "'$fragment' not in: $message")
    }

    private val twoFiles = arrayOf("V2__b.sql" to "SELECT 2;", "V1__a.sql" to "CREATE TABLE a (id INT);\r\nSELECT 1;\r\n")

    @Test
    fun `both Boot forms load like a plain jar, sorted, with checksums`() {
        val jar = bootJar(migrations(*twoFiles))
        for (url in listOf(legacyUrl(jar), nestedUrl(jar))) {
            val loaded = loaderOf(url).load("db/mig")
            assertEquals(listOf("1", "2"), loaded.map { it.migration.version.toString() })
            assertEquals(listOf("db/mig/V1__a.sql", "db/mig/V2__b.sql"), loaded.map { it.resource })
            assertEquals("CREATE TABLE a (id INT);\r\nSELECT 1;\r\n", loaded[0].sql)
            for (migration in loaded) assertEquals(MigrationChecksum.ofText(migration.sql), migration.migration.checksum)
        }
    }

    @Test
    fun `loads from a jar in a directory with spaces and writes nothing`() {
        val directory = temp.resolve("with space").createDirectories()
        val jar = bootJar(migrations(*twoFiles), name = "with space/my app.jar")
        val before = Files.list(directory).use { it.count() } + Files.list(temp).use { it.count() }
        assertEquals(2, loaderOf(legacyUrl(jar)).load("db/mig").size)
        assertEquals(2, loaderOf(nestedUrl(jar)).load("db/mig").size)
        assertEquals(before, Files.list(directory).use { it.count() } + Files.list(temp).use { it.count() })
    }

    @Test
    fun `lists direct children only and never a sibling directory with the same prefix`() {
        val files =
            migrations("V1__a.sql" to "SELECT 1;") +
                mapOf(
                    "BOOT-INF/classes/db/mig/sub/V2__b.sql" to bytes("SELECT 2;"),
                    "BOOT-INF/classes/db/mig2/V3__c.sql" to bytes("SELECT 3;"),
                    "BOOT-INF/classes/db/mig/../V4__d.sql" to bytes("SELECT 4;"),
                    "/V5__e.sql" to bytes("SELECT 5;"),
                    "BOOT-INF/lib/db/mig/V6__f.sql" to bytes("SELECT 6;"),
                )
        val jar = bootJar(files)
        for (url in listOf(legacyUrl(jar), nestedUrl(jar))) {
            assertEquals(listOf("1"), loaderOf(url).load("db/mig").map { it.migration.version.toString() })
        }
    }

    @Test
    fun `the file count, file size and total size limits give the plain jar messages`() {
        val jar = bootJar(migrations("V1__a.sql" to "x".repeat(60), "V2__b.sql" to "y".repeat(60), "V3__c.sql" to "z".repeat(60)))
        for (url in listOf(legacyUrl(jar), nestedUrl(jar))) {
            assertRejected("db/mig", "more than 2 files") { loaderOf(url, SqlResourceLimits(maxFiles = 2)).load("db/mig") }
            assertRejected("db/mig/V1__a.sql", "exceeds 50 bytes") {
                loaderOf(url, SqlResourceLimits(maxFileBytes = 50)).load("db/mig")
            }
            assertRejected("db/mig/V2__b.sql", "exceed 100 bytes in total") {
                loaderOf(url, SqlResourceLimits(maxTotalBytes = 100)).load("db/mig")
            }
        }
    }

    @Test
    fun `a highly compressible entry fails at the file limit`() {
        val jar = bootJar(migrations("V1__a.sql" to "-- ${" ".repeat(10 * 1024 * 1024)}"))
        assertTrue(Files.size(jar) < 100_000, "the archive must be small")
        for (url in listOf(legacyUrl(jar), nestedUrl(jar))) {
            assertRejected("db/mig/V1__a.sql", "exceeds 1048576 bytes") { loaderOf(url).load("db/mig") }
            assertRejected("db/mig/V1__a.sql", "exceeds 100 bytes") { loaderOf(url, SqlResourceLimits(maxFileBytes = 100)).load("db/mig") }
        }
    }

    @Test
    fun `a missing directory entry for the middle part is an error`() {
        val jar = bootJar(migrations("V1__a.sql" to "SELECT 1;"), directoryEntry = false)
        for (url in listOf(legacyUrl(jar), nestedUrl(jar))) {
            assertRejected("db/mig", "BOOT-INF/classes", "no entry") { loaderOf(url).load("db/mig") }
        }
    }

    @Test
    fun `a location that differs from the one asked for is refused`() {
        val jar = bootJar(migrations("V1__a.sql" to "SELECT 1;"))
        assertRejected("db/mig", "different directory") { loaderOf(legacyUrl(jar, location = "db/other")).load("db/mig") }
    }

    @Test
    fun `a jar in a jar is refused naming the location and the alternative`() {
        val jar = bootJar(migrations("V1__a.sql" to "SELECT 1;"))
        for (url in listOf(legacyUrl(jar, directory = "BOOT-INF/lib/dep.jar"), nestedUrl(jar, directory = "BOOT-INF/lib/dep.jar"))) {
            assertRejected("db/mig", "nested in another jar", "BOOT-INF/lib/dep.jar", "application's own resources") {
                loaderOf(url).load("db/mig")
            }
        }
    }

    @Test
    fun `unsafe or deeper nested urls are refused without opening anything`() {
        val jar = bootJar(migrations("V1__a.sql" to "SELECT 1;"))
        for (directory in listOf("BOOT-INF/..", "BOOT-INF/./classes", "BOOT-INF%5Cclasses")) {
            assertRejected("db/mig", "unsupported nested jar URL") { loaderOf(legacyUrl(jar, directory = directory)).load("db/mig") }
        }
        val deeper = URL(null, "jar:${jar.toUri()}!/BOOT-INF/classes!/db/mig!/x", rawHandler)
        assertRejected("unsupported nested jar URL", "nesting") { loaderOf(deeper).load("db/mig") }
        val remote = URL(null, "jar:http://host/app.jar!/BOOT-INF/classes!/db/mig", rawHandler)
        assertRejected("unsupported nested jar URL", "not a local file") { loaderOf(remote).load("db/mig") }
        val message = assertFailsWith<IllegalArgumentException> { loaderOf(remote).load("db/mig") }.message.orEmpty()
        assertFalse("host" in message || "http" in message || "app.jar" in message, "outer url leaked: $message")
    }

    @Test
    fun `a nested url with a jar that does not exist is refused`() {
        val missing = temp.resolve("missing.jar")
        assertFalse(Files.exists(missing))
        assertRejected("db/mig", "not a readable local file") { loaderOf(legacyUrl(missing)).load("db/mig") }
    }
}
