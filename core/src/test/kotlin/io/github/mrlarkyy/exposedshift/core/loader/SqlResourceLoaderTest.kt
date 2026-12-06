package io.github.mrlarkyy.exposedshift.core.loader

import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import java.io.IOException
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
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqlResourceLoaderTest {
    private val temp: Path = Files.createTempDirectory("shift-loader-test")

    private val opened = mutableListOf<URLClassLoader>()

    @AfterTest
    fun cleanUp() {
        opened.forEach { it.close() }
        temp.toFile().deleteRecursively()
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8)

    private fun directoryRoot(
        name: String,
        files: Map<String, ByteArray>,
        location: String = "db/mig",
    ): Path {
        val root = temp.resolve(name).createDirectories()
        val directory = root.resolve(location).createDirectories()
        for ((fileName, content) in files) {
            val target = directory.resolve(fileName)
            target.parent.createDirectories()
            target.writeBytes(content)
        }
        return root
    }

    private fun jar(
        name: String,
        files: Map<String, ByteArray>,
        directoryEntries: Boolean = true,
        location: String = "db/mig",
    ): Path {
        val path = temp.resolve(name)
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            if (directoryEntries) {
                out.putNextEntry(JarEntry("db/"))
                out.closeEntry()
                out.putNextEntry(JarEntry("$location/"))
                out.closeEntry()
            }
            for ((fileName, content) in files) {
                out.putNextEntry(JarEntry("$location/$fileName"))
                out.write(content)
                out.closeEntry()
            }
        }
        return path
    }

    private fun loaderOf(
        vararg roots: Path,
        limits: SqlResourceLimits = SqlResourceLimits.DEFAULT,
    ): SqlResourceLoader {
        val urls = roots.map { it.toUri().toURL() }.toTypedArray()
        val classLoader = URLClassLoader(urls, null)
        opened.add(classLoader)
        return SqlResourceLoader(classLoader, limits)
    }

    private fun assertRejected(
        vararg fragments: String,
        block: () -> Unit,
    ) {
        val message = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()
        for (fragment in fragments) assertTrue(fragment in message, "'$fragment' not in: $message")
    }

    private fun assertNoLocation(message: String) {
        assertFalse("file:" in message || "jar:" in message || temp.toString() in message, "location leaked: $message")
    }

    @Test
    fun `loads the test resources in version order`() {
        val loaded = SqlResourceLoader().load("db/shift-test")
        assertEquals(
            listOf("1", "2", "10"),
            loaded.map { it.migration.version.toString() },
        )
        assertEquals(listOf("init", "add email", "third step"), loaded.map { it.migration.description })
        assertTrue(loaded.all { it.migration.kind == MigrationKind.SQL })
        assertEquals("db/shift-test/V1__init.sql", loaded[0].resource)
        for (migration in loaded) assertEquals(MigrationChecksum.ofText(migration.sql), migration.migration.checksum)
    }

    @Test
    fun `removes a byte order mark and keeps the sql otherwise verbatim`() {
        val loaded = SqlResourceLoader().load("db/shift-test/")
        assertEquals("ALTER TABLE users ADD email VARCHAR(100);\n", loaded[1].sql)
        assertEquals("CREATE TABLE users (id INT);\nCREATE INDEX i ON users (id);\n", loaded[0].sql)
    }

    @Test
    fun `keeps CRLF in the text and normalises it in the checksum`() {
        val crlf = "CREATE TABLE a (id INT);\r\nSELECT 1;\r\n"
        val root = directoryRoot("r", mapOf("V1__a.sql" to bytes(crlf)))
        val loaded = loaderOf(root).load("db/mig")
        assertEquals(crlf, loaded.single().sql)
        assertEquals(MigrationChecksum.ofText("CREATE TABLE a (id INT);\nSELECT 1;"), loaded.single().migration.checksum)
    }

    @Test
    fun `does not include the sql text in toString`() {
        val loaded = SqlResourceLoader().load("db/shift-test")
        assertFalse("CREATE TABLE" in loaded[0].toString())
        assertEquals(loaded[0], SqlResourceLoader().load("db/shift-test")[0])
        assertEquals(loaded[0].hashCode(), SqlResourceLoader().load("db/shift-test")[0].hashCode())
    }

    @Test
    fun `loads from a directory root and sorts numerically`() {
        val root =
            directoryRoot(
                "r",
                mapOf(
                    "V10__c.sql" to bytes("select 3;"),
                    "V2__b.sql" to bytes("select 2;"),
                    "V1.5__a.sql" to bytes("select 1;"),
                    "notes.txt" to bytes("ignored"),
                ),
            )
        val loaded = loaderOf(root).load("db/mig")
        assertEquals(listOf("1.5", "2", "10"), loaded.map { it.migration.version.toString() })
        assertEquals(MigrationVersion.parse("2"), loaded[1].migration.version)
    }

    @Test
    fun `loads from a jar root and the jar can be deleted afterwards`() {
        val jar = jar("m.jar", mapOf("V1__a.sql" to bytes("select 1;"), "V2__b.sql" to bytes("select 2;")))
        val classLoader = URLClassLoader(arrayOf(jar.toUri().toURL()), null)
        val loaded = classLoader.use { SqlResourceLoader(it).load("db/mig") }
        assertEquals(listOf("1", "2"), loaded.map { it.migration.version.toString() })
        Files.delete(jar)
        assertFalse(Files.exists(jar))
    }

    @Test
    fun `loads from a jar built without directory entries`() {
        val jar = jar("m.jar", mapOf("V1__a.sql" to bytes("select 1;"), "V2__b.sql" to bytes("select 2;")), directoryEntries = false)
        val loaded = loaderOf(jar).load("db/mig")
        assertEquals(listOf("1", "2"), loaded.map { it.migration.version.toString() })
        assertEquals("select 1;", loaded[0].sql)
    }

    @Test
    fun `a jar without directory entries and one with them together list each file once`() {
        val bare = jar("bare.jar", mapOf("V1__a.sql" to bytes("select 1;")), directoryEntries = false)
        val full = jar("full.jar", mapOf("V2__b.sql" to bytes("select 2;")))
        val loaded = loaderOf(bare, full, bare).load("db/mig")
        assertEquals(listOf("1", "2"), loaded.map { it.migration.version.toString() })
    }

    @Test
    fun `a jar without directory entries and without the location is not a root`() {
        val other = jar("other.jar", mapOf("V1__a.sql" to bytes("select 1;")), directoryEntries = false, location = "db/other")
        assertRejected("db/mig", "was not found") { loaderOf(other).load("db/mig") }
    }

    @Test
    fun `finds the jar through the parent of the class loader`() {
        val bare = jar("bare.jar", mapOf("V1__a.sql" to bytes("select 1;")), directoryEntries = false)
        val parent = URLClassLoader(arrayOf(bare.toUri().toURL()), null)
        val child = URLClassLoader(emptyArray(), parent)
        opened.add(parent)
        opened.add(child)
        assertEquals(listOf("1"), SqlResourceLoader(child).load("db/mig").map { it.migration.version.toString() })
    }

    @Test
    fun `a file listed in a bare jar counts against the file limit`() {
        val bare = jar("bare.jar", mapOf("V1__a.sql" to bytes("select 1;"), "notes.txt" to bytes("x")), directoryEntries = false)
        assertRejected("db/mig", "more than 1 files") { loaderOf(bare, limits = SqlResourceLimits(maxFiles = 1)).load("db/mig") }
    }

    @Test
    fun `does not descend into subdirectories`() {
        val root =
            directoryRoot(
                "r",
                mapOf("V1__a.sql" to bytes("select 1;"), "sub/V2__b.sql" to bytes("select 2;")),
            )
        assertEquals(listOf("1"), loaderOf(root).load("db/mig").map { it.migration.version.toString() })
        val jar = jar("m.jar", mapOf("V1__a.sql" to bytes("select 1;"), "sub/V2__b.sql" to bytes("select 2;")))
        assertEquals(listOf("1"), loaderOf(jar).load("db/mig").map { it.migration.version.toString() })
    }

    @Test
    fun `a file of exactly the size limit loads and one byte more fails naming the file`() {
        val limits = SqlResourceLimits(maxFileBytes = 100)
        val exact = directoryRoot("exact", mapOf("V1__a.sql" to ByteArray(100) { 'x'.code.toByte() }))
        val loaded = loaderOf(exact, limits = limits).load("db/mig")
        assertEquals(100, loaded.single().sql.length)
        val over = directoryRoot("over", mapOf("V1__a.sql" to ByteArray(101) { 'x'.code.toByte() }))
        assertRejected("db/mig/V1__a.sql", "exceeds 100 bytes") { loaderOf(over, limits = limits).load("db/mig") }
    }

    @Test
    fun `an oversized jar entry is bounded whatever size it claims`() {
        val jar = jar("big.jar", mapOf("V1__a.sql" to ByteArray(5000) { 'x'.code.toByte() }))
        assertRejected("db/mig/V1__a.sql", "exceeds 100 bytes") {
            loaderOf(jar, limits = SqlResourceLimits(maxFileBytes = 100)).load("db/mig")
        }
    }

    @Test
    fun `rejects empty, blank and byte order mark only files`() {
        val cases =
            mapOf(
                "V1__empty.sql" to ByteArray(0),
                "V2__blank.sql" to bytes(" \r\n\t\n"),
                "V3__bom.sql" to byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()),
            )
        for ((name, content) in cases) {
            val root = directoryRoot("r-$name", mapOf(name to content))
            assertRejected("db/mig/$name", "is empty") { loaderOf(root).load("db/mig") }
        }
    }

    @Test
    fun `rejects invalid utf-8 and encoded surrogates`() {
        val invalid = byteArrayOf(0xC3.toByte(), 0x28)
        val surrogate = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())
        for ((index, content) in listOf(invalid, surrogate).withIndex()) {
            val root = directoryRoot("r$index", mapOf("V1__a.sql" to content))
            assertRejected("db/mig/V1__a.sql", "not valid UTF-8") { loaderOf(root).load("db/mig") }
        }
    }

    @Test
    fun `rejects more files than the limit before reading any`() {
        val invalid = byteArrayOf(0xC3.toByte(), 0x28)
        val files =
            mapOf(
                "V1__a.sql" to invalid,
                "V2__b.sql" to invalid,
                "V3__c.sql" to bytes("select 3;"),
                "bad name.sql" to bytes("select 4;"),
                "V5__e.sql" to ByteArray(0),
            )
        val root = directoryRoot("r", files)
        assertRejected("db/mig", "more than 3 files") {
            loaderOf(root, limits = SqlResourceLimits(maxFiles = 3)).load("db/mig")
        }
        val archive = jar("many.jar", files)
        assertRejected("db/mig", "more than 3 files") {
            loaderOf(archive, limits = SqlResourceLimits(maxFiles = 3)).load("db/mig")
        }
    }

    @Test
    fun `files that are not sql count against the limit while listing`() {
        val files = mapOf("V1__a.sql" to bytes("select 1;"), "a.txt" to bytes("x"), "b.txt" to bytes("x"), "c.md" to bytes("x"))
        val root = directoryRoot("r", files)
        val archive = jar("files.jar", files)
        for (location in listOf(root, archive)) {
            assertRejected("db/mig", "more than 3 files") {
                loaderOf(location, limits = SqlResourceLimits(maxFiles = 3)).load("db/mig")
            }
            assertEquals(1, loaderOf(location, limits = SqlResourceLimits(maxFiles = 4)).load("db/mig").size)
        }
    }

    @Test
    fun `returns a read-only list`() {
        val root = directoryRoot("r", mapOf("V1__a.sql" to bytes("select 1;")))
        val loaded = loaderOf(root).load("db/mig")
        assertFailsWith<UnsupportedOperationException> { (loaded as MutableList<SqlMigration>).clear() }
    }

    @Test
    fun `rejects a location that resolves to a file`() {
        val file = temp.resolve("plain.txt")
        file.writeBytes(bytes("x"))
        val custom =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> = Collections.enumeration(listOf(file.toUri().toURL()))
            }
        assertRejected("db/mig", "is not a directory") { SqlResourceLoader(custom).load("db/mig") }
    }

    @Test
    fun `rejects a jar url whose jar is not a local file before connecting`() {
        var connected = false
        val handler =
            object : URLStreamHandler() {
                override fun openConnection(url: URL): URLConnection {
                    connected = true
                    throw IOException("must not connect")
                }
            }
        val custom =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> =
                    Collections.enumeration(listOf(URL("jar", "", -1, "http://example.invalid/a.jar!/db/mig", handler)))
            }
        assertRejected("db/mig", "not a local file") { SqlResourceLoader(custom).load("db/mig") }
        assertFalse(connected)
    }

    @Test
    fun `rejects a jar url naming a different entry than the location`() {
        val jarPath = jar("other.jar", mapOf("V1__a.sql" to bytes("select 1;")), location = "db/other")
        val custom =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> =
                    Collections.enumeration(listOf(URL("jar:${jarPath.toUri()}!/db/other")))
            }
        assertRejected("db/mig", "resolves to the jar entry", "db/other", "different directory") {
            SqlResourceLoader(custom).load("db/mig")
        }
    }

    @Test
    fun `rejects a total size over the limit`() {
        val root =
            directoryRoot(
                "r",
                mapOf("V1__a.sql" to ByteArray(100) { 'x'.code.toByte() }, "V2__b.sql" to ByteArray(100) { 'y'.code.toByte() }),
            )
        assertRejected("db/mig/V2__b.sql", "150 bytes in total") {
            loaderOf(root, limits = SqlResourceLimits(maxTotalBytes = 150)).load("db/mig")
        }
    }

    @Test
    fun `rejects a missing location and a location without sql files`() {
        val empty = directoryRoot("empty", mapOf("notes.txt" to bytes("x")))
        assertRejected("db/none", "was not found") { loaderOf(empty).load("db/none") }
        assertRejected("db/mig", "no SQL migrations") { loaderOf(empty).load("db/mig") }
    }

    @Test
    fun `rejects equal versions written differently`() {
        val root = directoryRoot("r", mapOf("V1__a.sql" to bytes("select 1;"), "V1.0__b.sql" to bytes("select 2;")))
        assertRejected("Duplicate migration version", "db/mig/V1.0__b.sql", "db/mig/V1__a.sql") { loaderOf(root).load("db/mig") }
    }

    @Test
    fun `rejects the same resource path in two roots`() {
        val first = directoryRoot("one", mapOf("V1__a.sql" to bytes("select 1;")))
        val second = directoryRoot("two", mapOf("V1__a.sql" to bytes("select 2;")))
        val message = assertFailsWith<IllegalArgumentException> { loaderOf(first, second).load("db/mig") }.message.orEmpty()
        assertTrue("Duplicate SQL migration file" in message && "db/mig/V1__a.sql" in message, message)
        assertTrue("two class path roots" in message, message)
        assertNoLocation(message)
    }

    @Test
    fun `merges different files of two roots`() {
        val first = directoryRoot("one", mapOf("V1__a.sql" to bytes("select 1;")))
        val second = jar("two.jar", mapOf("V2__b.sql" to bytes("select 2;")))
        assertEquals(listOf("1", "2"), loaderOf(first, second).load("db/mig").map { it.migration.version.toString() })
    }

    @Test
    fun `names the file for a bad name and a bad description`() {
        val root = directoryRoot("r", mapOf("V1__a.sql" to bytes("select 1;"), "v2__b.sql" to bytes("select 2;")))
        assertRejected("db/mig/v2__b.sql") { loaderOf(root).load("db/mig") }
    }

    @Test
    fun `rejects an invalid location before any lookup`() {
        var asked = false
        val spy =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> {
                    asked = true
                    return Collections.emptyEnumeration()
                }
            }
        for (location in listOf("", "/db", "db/../x", "db\\m", "classpath:db", "db//m")) {
            assertFailsWith<IllegalArgumentException> { SqlResourceLoader(spy).load(location) }
        }
        assertFalse(asked)
    }

    @Test
    fun `rejects an unsupported url protocol naming it`() {
        val handler =
            object : URLStreamHandler() {
                override fun openConnection(url: URL): URLConnection = throw IOException("not used")
            }
        val custom =
            object : ClassLoader(null) {
                override fun getResources(name: String): Enumeration<URL> =
                    Collections.enumeration(listOf(URL("shiftcustom", "", -1, "/db/mig", handler)))
            }
        assertRejected("db/mig", "shiftcustom") { SqlResourceLoader(custom).load("db/mig") }
    }
}
