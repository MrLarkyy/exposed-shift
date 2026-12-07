package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import java.net.JarURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Enumeration
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarEntry
import java.util.jar.JarFile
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

    private fun innerJar(vararg files: Pair<String, String>): Path {
        val path = temp.resolve("inner-${files.size}-${System.nanoTime()}.jar")
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            for (directory in listOf("db/", "db/mig/")) {
                out.putNextEntry(JarEntry(directory))
                out.closeEntry()
            }
            for ((entryName, sql) in files) {
                out.putNextEntry(JarEntry(entryName))
                out.write(bytes(sql))
                out.closeEntry()
            }
        }
        return path
    }

    private fun libMigrations(vararg files: Pair<String, String>): Path {
        val prefixed = files.map { "db/mig/${it.first}" to it.second }
        return innerJar(*prefixed.toTypedArray())
    }

    private fun fatJar(
        inner: Path,
        classes: Map<String, ByteArray> = emptyMap(),
    ): Path {
        val files = classes + ("BOOT-INF/lib/dep.jar" to Files.readAllBytes(inner))
        val path = bootJar(files, name = "fat-${System.nanoTime()}.jar")
        return path
    }

    private fun libUrls(
        outer: Path,
        handler: URLStreamHandler,
        location: String = "db/mig",
    ): List<URL> =
        listOf(
            URL(null, "jar:${outer.toUri()}!/BOOT-INF/lib/dep.jar!/$location", handler),
            URL(null, "jar:nested:${outer.toUri().rawPath}/!BOOT-INF/lib/dep.jar!/$location", handler),
            URL(null, "jar:nested:${outer.toUri().rawPath}/!BOOT-INF/lib/dep.jar/!/$location", handler),
        )

    private fun loaderOfAll(
        urls: List<URL>,
        limits: SqlResourceLimits = SqlResourceLimits.DEFAULT,
    ): SqlResourceLoader {
        val classLoader =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> = Collections.enumeration(urls)
            }
        return SqlResourceLoader(classLoader, limits)
    }

    @Test
    fun `a jar in a Boot lib jar loads in every form, sorted, with checksums`() {
        val inner = libMigrations(*twoFiles)
        val outer = fatJar(inner)
        for (url in libUrls(outer, FakeLauncherHandler(inner))) {
            val loaded = loaderOf(url).load("db/mig")
            assertEquals(listOf("1", "2"), loaded.map { it.migration.version.toString() })
            assertEquals(listOf("db/mig/V1__a.sql", "db/mig/V2__b.sql"), loaded.map { it.resource })
            assertEquals("CREATE TABLE a (id INT);\r\nSELECT 1;\r\n", loaded[0].sql)
            for (migration in loaded) assertEquals(MigrationChecksum.ofText(migration.sql), migration.migration.checksum)
        }
    }

    @Test
    fun `application classes and a lib jar with the same location are merged`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;", "V2__b.sql" to "SELECT 2;")
        val outer = fatJar(inner, migrations("V3__c.sql" to "SELECT 3;"))
        val handler = FakeLauncherHandler(inner)
        for (lib in libUrls(outer, handler)) {
            val loaded = loaderOfAll(listOf(legacyUrl(outer), lib)).load("db/mig")
            assertEquals(listOf("1", "2", "3"), loaded.map { it.migration.version.toString() })
        }
    }

    @Test
    fun `the same file or version in classes and a lib jar is a duplicate error naming the resource`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        val sameFile = fatJar(inner, migrations("V1__a.sql" to "SELECT 1;"))
        val lib = libUrls(sameFile, FakeLauncherHandler(inner)).first()
        assertRejected("Duplicate SQL migration file", "db/mig/V1__a.sql") { loaderOfAll(listOf(legacyUrl(sameFile), lib)).load("db/mig") }
        val sameVersion = fatJar(inner, migrations("V1__other.sql" to "SELECT 9;"))
        val other = libUrls(sameVersion, FakeLauncherHandler(inner)).first()
        assertRejected("Duplicate migration version", "db/mig/V1__other.sql") {
            loaderOfAll(listOf(legacyUrl(sameVersion), other)).load("db/mig")
        }
    }

    @Test
    fun `the lib jar file is closed after loading and after a limit failure`() {
        val inner = libMigrations("V1__a.sql" to "x".repeat(60), "V2__b.sql" to "y".repeat(60))
        val outer = fatJar(inner)
        val loaded = FakeLauncherHandler(inner)
        assertEquals(2, loaderOf(libUrls(outer, loaded).first()).load("db/mig").size)
        assertEquals(1, loaded.closed.get())
        val failed = FakeLauncherHandler(inner)
        val oneFile = SqlResourceLimits(maxFiles = 1)
        assertRejected("db/mig", "more than 1 files") { loaderOf(libUrls(outer, failed).first(), oneFile).load("db/mig") }
        assertEquals(1, failed.closed.get())
        val tooBig = FakeLauncherHandler(inner)
        assertRejected("db/mig/V1__a.sql", "exceeds 50 bytes") {
            loaderOf(libUrls(outer, tooBig).first(), SqlResourceLimits(maxFileBytes = 50)).load("db/mig")
        }
        assertEquals(1, tooBig.closed.get())
    }

    @Test
    fun `limits apply inside a lib jar`() {
        val inner = libMigrations("V1__a.sql" to "x".repeat(60), "V2__b.sql" to "y".repeat(60), "V3__c.sql" to "z".repeat(60))
        val outer = fatJar(inner)
        for (url in libUrls(outer, FakeLauncherHandler(inner))) {
            assertRejected("db/mig", "more than 2 files") { loaderOf(url, SqlResourceLimits(maxFiles = 2)).load("db/mig") }
            assertRejected("db/mig/V1__a.sql", "exceeds 50 bytes") { loaderOf(url, SqlResourceLimits(maxFileBytes = 50)).load("db/mig") }
            assertRejected("db/mig/V2__b.sql", "exceed 100 bytes in total") {
                loaderOf(url, SqlResourceLimits(maxTotalBytes = 100)).load("db/mig")
            }
        }
        val compressible = libMigrations("V1__a.sql" to "-- ${" ".repeat(10 * 1024 * 1024)}")
        val big = fatJar(compressible)
        for (url in libUrls(big, FakeLauncherHandler(compressible))) {
            assertRejected("db/mig/V1__a.sql", "exceeds 1048576 bytes") { loaderOf(url).load("db/mig") }
        }
    }

    @Test
    fun `a lib jar lists only the direct children of the location`() {
        val inner =
            innerJar(
                "db/mig/V1__a.sql" to "SELECT 1;",
                "db/mig/sub/V2__b.sql" to "SELECT 2;",
                "db/mig2/V3__c.sql" to "SELECT 3;",
                "db/V4__d.sql" to "SELECT 4;",
            )
        val outer = fatJar(inner)
        for (url in libUrls(outer, FakeLauncherHandler(inner))) {
            assertEquals(listOf("1"), loaderOf(url).load("db/mig").map { it.migration.version.toString() })
        }
    }

    @Test
    fun `a lib jar entry that differs from the location is refused`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        val outer = fatJar(inner)
        val handler = FakeLauncherHandler(inner) { "db/other" }
        assertRejected("db/mig", "different directory", "BOOT-INF/lib/dep.jar") { loaderOf(libUrls(outer, handler).first()).load("db/mig") }
        assertEquals(0, handler.closed.get())
        val none = FakeLauncherHandler(inner) { null }
        assertRejected("db/mig", "different directory") { loaderOf(libUrls(outer, none).first()).load("db/mig") }
    }

    @Test
    fun `a connection with the JDK entry name on a lib jar url is refused before the jar is opened`() {
        val outer = fatJar(libMigrations("V1__a.sql" to "SELECT 1;"))
        val spec = "jar:${outer.toUri()}!/BOOT-INF/lib/dep.jar!/db/mig"
        val attempts = AtomicInteger()
        val handler =
            object : URLStreamHandler() {
                override fun openConnection(url: URL): URLConnection =
                    object : JarURLConnection(URL(spec)) {
                        override fun getJarFile(): JarFile {
                            attempts.incrementAndGet()
                            throw AssertionError("the jar must not be opened")
                        }

                        override fun connect() {
                            attempts.incrementAndGet()
                            throw AssertionError("the connection must not be established")
                        }
                    }

                override fun parseURL(
                    url: URL,
                    spec: String,
                    start: Int,
                    limit: Int,
                ) {
                    setURL(url, "jar", null, -1, null, null, spec.substring(start, limit), null, null)
                }
            }
        assertRejected("db/mig", "different directory") { loaderOf(URL(null, spec, handler)).load("db/mig") }
        assertEquals(0, attempts.get())
    }

    @Test
    fun `a dependency jar name with a plus sign or a space loads in every form`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        for (name in listOf("dep-1.0.0+build.1.jar", "my dep.jar")) {
            val outer = bootJar(mapOf("BOOT-INF/lib/$name" to Files.readAllBytes(inner)), name = "fat-${System.nanoTime()}.jar")
            val handler = FakeLauncherHandler(inner)
            val encoded = name.replace(" ", "%20")
            val base = outer.toUri().rawPath
            val urls =
                listOf(
                    URL(null, "jar:${outer.toUri()}!/BOOT-INF/lib/$encoded!/db/mig", handler),
                    URL(null, "jar:nested:$base/!BOOT-INF/lib/$encoded!/db/mig", handler),
                    URL(null, "jar:nested:$base/!BOOT-INF/lib/$encoded/!/db/mig", handler),
                )
            for (url in urls) {
                assertEquals(listOf("1"), loaderOf(url).load("db/mig").map { it.migration.version.toString() }, name)
            }
        }
    }

    @Test
    fun `an unsafe dependency jar name is refused without opening anything`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        val outer = fatJar(inner)
        val handler = FakeLauncherHandler(inner)
        val base = outer.toUri().rawPath
        val names =
            listOf(
                "BOOT-INF/lib/../dep.jar",
                "BOOT-INF/lib/a%5Cb.jar",
                "BOOT-INF/lib/a%00b.jar",
                "BOOT-INF/lib/.jar",
                "BOOT-INF/lib/%2E%2E/dep.jar",
            )
        for (name in names) {
            val url = URL(null, "jar:nested:$base/!$name!/db/mig", handler)
            assertRejected("unsupported nested jar URL", "nested directory") { loaderOf(url).load("db/mig") }
        }
        val tooLong = URL(null, "jar:nested:$base/!BOOT-INF/lib/${"a".repeat(600)}.jar!/db/mig", handler)
        assertRejected("unsupported nested jar URL", "longer than") { loaderOf(tooLong).load("db/mig") }
        assertEquals(0, handler.opened.get())
    }

    @Test
    fun `a lib jar url with a remote, missing or deeper nested outer jar is refused before connecting`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        val outer = fatJar(inner)
        val handler = FakeLauncherHandler(inner)
        val remote = URL(null, "jar:http://host/app.jar!/BOOT-INF/lib/dep.jar!/db/mig", handler)
        assertRejected("unsupported nested jar URL", "not a local file") { loaderOf(remote).load("db/mig") }
        val missing = temp.resolve("missing.jar")
        assertRejected("db/mig", "not a readable local file") { loaderOf(libUrls(missing, handler).first()).load("db/mig") }
        val deeper = URL(null, "jar:${outer.toUri()}!/BOOT-INF/lib/dep.jar!/db/mig!/x", handler)
        assertRejected("unsupported nested jar URL", "nesting") { loaderOf(deeper).load("db/mig") }
        assertEquals(0, handler.opened.get())
    }

    @Test
    fun `lib jar error messages carry no url or path`() {
        val inner = libMigrations("V1__a.sql" to "SELECT 1;")
        val outer = fatJar(inner)
        val handler = FakeLauncherHandler(inner) { "db/other" }
        val url = libUrls(outer, handler).first()
        val message = assertFailsWith<IllegalArgumentException> { loaderOf(url).load("db/mig") }.message.orEmpty()
        assertFalse(temp.toString() in message, message)
        assertFalse("file:" in message, message)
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
