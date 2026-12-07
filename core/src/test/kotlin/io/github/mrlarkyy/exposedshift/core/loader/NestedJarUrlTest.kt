package io.github.mrlarkyy.exposedshift.core.loader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NestedJarUrlTest {
    private fun parsed(path: String): NestedJarUrl.Directory = assertIs<NestedJarUrl.Directory>(NestedJarUrl.parse(path))

    private fun assertRejected(
        path: String,
        fragment: String? = null,
    ) {
        val message = assertFailsWith<IllegalArgumentException>(path) { NestedJarUrl.parse(path) }.message.orEmpty()
        if (fragment != null) assertTrue(fragment in message, "'$fragment' not in: $message")
    }

    @Test
    fun `parses the legacy Boot form`() {
        val url = parsed("file:/opt/app/app.jar!/BOOT-INF/classes!/db/migration")
        assertEquals("app.jar", url.outerJar.fileName.toString())
        assertEquals("BOOT-INF/classes", url.directory)
        assertEquals("db/migration", url.location)
    }

    @Test
    fun `parses the nested Boot form`() {
        val url = parsed("nested:/opt/app/app.jar/!BOOT-INF/classes/!/db/migration/")
        assertEquals("app.jar", url.outerJar.fileName.toString())
        assertEquals("BOOT-INF/classes", url.directory)
        assertEquals("db/migration", url.location)
    }

    @Test
    fun `parses a drive letter with and without a leading slash`() {
        val withSlash = NestedJarUrl.parse("nested:/C:/work/app.jar/!BOOT-INF/classes/!/db/m")
        val without = NestedJarUrl.parse("nested:C:/work/app.jar/!BOOT-INF/classes/!/db/m")
        assertEquals(withSlash, without)
    }

    @Test
    fun `decodes percent escapes in every part`() {
        val url = parsed("nested:/opt/my%20app/app.jar/!BOOT-INF/classes/!/db/mig%2Dration")
        assertTrue(url.outerJar.toString().contains("my app"), url.outerJar.toString())
        assertEquals("db/mig-ration", url.location)
        val legacy = parsed("file:/a/b.jar!/BOOT-INF/%63lasses!/db/m")
        assertEquals("BOOT-INF/classes", legacy.directory)
        assertEquals("db/m", legacy.location)
    }

    @Test
    fun `a plain jar url is not nested`() {
        assertNull(NestedJarUrl.parse("file:/opt/app/app.jar!/db/migration"))
        assertNull(NestedJarUrl.parse("file:/opt/app/app.jar!/db/migration/"))
        assertNull(NestedJarUrl.parse("nested:/opt/app/app.jar/!db/migration"))
        assertNull(NestedJarUrl.parse("file:/opt/app/app.jar"))
    }

    @Test
    fun `rejects dot, dot-dot, empty and backslash segments and absolute middle parts`() {
        for (directory in listOf("..", "BOOT-INF/..", ".", "BOOT-INF/./classes", "BOOT-INF//classes", "BOOT-INF\\classes", "/BOOT-INF")) {
            assertRejected("file:/a/b.jar!/$directory!/db/m")
            assertRejected("nested:/a/b.jar/!$directory/!/db/m")
        }
        for (location in listOf("..", "db/../x", "db/./m", "db//m", "db\\m", "/db", "")) {
            assertRejected("file:/a/b.jar!/BOOT-INF/classes!/$location")
        }
    }

    @Test
    fun `rejects encoded traversal and malformed escapes`() {
        assertRejected("file:/a/b.jar!/%2E%2E!/db/m")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db%2F..%2Fx")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db%5Cm")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db%2")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db%zz")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db%C3%28")
    }

    @Test
    fun `rejects deeper nesting`() {
        assertRejected("file:/a/b.jar!/x.jar!/y.jar!/db/m", "nesting")
        assertRejected("nested:/a/b.jar/!lib/x.jar/!lib/y.jar/!/db/m", "nesting")
        assertRejected("file:/a/b.jar!/BOOT-INF/classes!/db!/m", "nesting")
    }

    @Test
    fun `rejects an outer jar that is not a local file`() {
        assertRejected("http://host/app.jar!/BOOT-INF/classes!/db/m", "not a local file")
        assertRejected("file://host/app.jar!/BOOT-INF/classes!/db/m", "not a local file")
        assertRejected("file:/a/b c.jar!/BOOT-INF/classes!/db/m")
    }

    @Test
    fun `reports a directory that is a jar as a jar in a jar`() {
        val url = NestedJarUrl.parse("file:/opt/app/app.jar!/BOOT-INF/lib/dep.jar!/db/migration")
        val jarInJar = assertIs<NestedJarUrl.JarInJar>(url)
        assertEquals("app.jar", jarInJar.outerJar.fileName.toString())
        assertEquals("BOOT-INF/lib/dep.jar", jarInJar.directory)
        assertEquals("db/migration", jarInJar.location)
        val modern = NestedJarUrl.parse("nested:/opt/app/app.jar/!BOOT-INF/lib/dep.jar/!/db/migration")
        assertEquals(url, modern)
        val bootStyle = NestedJarUrl.parse("nested:/opt/app/app.jar/!BOOT-INF/lib/dep.jar!/db/migration")
        assertEquals(url, bootStyle)
        assertIs<NestedJarUrl.JarInJar>(NestedJarUrl.parse("file:/a/b.jar!/lib/DEP.JAR!/db/m"))
    }

    @Test
    fun `a jar in a jar carries the outer jar with a drive letter and an escaped space`() {
        val drive = assertIs<NestedJarUrl.JarInJar>(NestedJarUrl.parse("nested:/C:/work/app.jar/!BOOT-INF/lib/dep.jar/!/db/m"))
        val driveWithout = NestedJarUrl.parse("nested:C:/work/app.jar/!BOOT-INF/lib/dep.jar/!/db/m")
        assertEquals(drive, driveWithout)
        val spaced = assertIs<NestedJarUrl.JarInJar>(NestedJarUrl.parse("nested:/opt/my%20app/app.jar/!BOOT-INF/lib/dep.jar/!/db/m"))
        assertTrue(spaced.outerJar.toString().contains("my app"), spaced.outerJar.toString())
    }

    @Test
    fun `a jar in a jar accepts a plus sign and a space in the jar name in both url forms`() {
        val plus =
            listOf(
                "file:/a/b.jar!/BOOT-INF/lib/dep-1.0.0+build.1.jar!/db/m",
                "nested:/a/b.jar/!BOOT-INF/lib/dep-1.0.0+build.1.jar!/db/m",
                "nested:/a/b.jar/!BOOT-INF/lib/dep-1.0.0%2Bbuild.1.jar/!/db/m",
            )
        for (spec in plus) {
            val url = assertIs<NestedJarUrl.JarInJar>(NestedJarUrl.parse(spec))
            assertEquals("BOOT-INF/lib/dep-1.0.0+build.1.jar", url.directory)
        }
        val spaced = listOf("file:/a/b.jar!/BOOT-INF/lib/my%20dep.jar!/db/m", "nested:/a/b.jar/!BOOT-INF/lib/my%20dep.jar/!/db/m")
        for (spec in spaced) {
            val url = assertIs<NestedJarUrl.JarInJar>(NestedJarUrl.parse(spec))
            assertEquals("BOOT-INF/lib/my dep.jar", url.directory)
        }
    }

    @Test
    fun `a jar in a jar refuses an unsafe jar name without echoing it`() {
        val names =
            listOf(
                "BOOT-INF/lib/../dep.jar",
                "BOOT-INF/lib/./dep.jar",
                "BOOT-INF//dep.jar",
                "BOOT-INF/lib/a%5Cb.jar",
                "BOOT-INF/lib/a%00b.jar",
                "BOOT-INF/lib/.jar",
                "%2E%2E/dep.jar",
            )
        for (name in names) {
            val e = assertFailsWith<IllegalArgumentException>(name) { NestedJarUrl.parse("nested:/a/b.jar/!$name!/db/m") }
            assertFalse("dep" in e.message.orEmpty(), e.message)
        }
        assertFailsWith<IllegalArgumentException> { NestedJarUrl.parse("file:/a/b.jar!/BOOT-INF/lib/${"a".repeat(600)}.jar!/db/m") }
    }

    @Test
    fun `a jar in a jar with a remote outer jar is rejected`() {
        assertRejected("http://host/app.jar!/BOOT-INF/lib/dep.jar!/db/m", "not a local file")
        assertRejected("file://host/app.jar!/BOOT-INF/lib/dep.jar!/db/m", "not a local file")
    }
}
