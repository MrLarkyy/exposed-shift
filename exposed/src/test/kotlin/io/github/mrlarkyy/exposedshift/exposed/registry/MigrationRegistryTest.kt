package io.github.mrlarkyy.exposedshift.exposed.registry

import io.github.mrlarkyy.exposedshift.core.loader.SqlResourceLimits
import io.github.mrlarkyy.exposedshift.core.migration.MigrationChecksum
import io.github.mrlarkyy.exposedshift.core.migration.MigrationKind
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.net.URLClassLoader
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MigrationRegistryTest {
    private object Items : Table("registry_items") {
        val id = integer("id")
    }

    private fun versions(registry: MigrationRegistry) = registry.migrationSet.migrations.map { it.version.toString() }

    private fun checksumOf(registry: MigrationRegistry): MigrationChecksum {
        val migration = registry.migrationSet.migrations.single()
        return migration.checksum
    }

    private fun assertRejected(
        vararg fragments: String,
        block: () -> Unit,
    ) {
        val message = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()
        for (fragment in fragments) assertTrue(fragment in message, "'$fragment' not in: $message")
    }

    @Test
    fun `combines kotlin and sql migrations in ascending order`() {
        val registry =
            MigrationRegistry.build {
                kotlin("2", "kotlin step") { }
                sql("db/shift-registry")
            }
        assertEquals(listOf("1", "2", "3"), versions(registry))
        val kinds = registry.migrationSet.migrations.map { it.kind }
        assertEquals(listOf(MigrationKind.SQL, MigrationKind.KOTLIN, MigrationKind.SQL), kinds)
        assertEquals(3, registry.entries.size)
        assertIs<RegisteredMigration.Sql>(registry.entry(MigrationVersion.parse("1")))
        assertIs<RegisteredMigration.Kotlin>(registry.entry(MigrationVersion.parse("2")))
        assertNull(registry.entry(MigrationVersion.parse("9")))
    }

    @Test
    fun `sql migrations carry their sql and checksum`() {
        val registry = MigrationRegistry.build { sql("db/shift-registry/", SqlResourceLimits.DEFAULT) }
        val entry = assertIs<RegisteredMigration.Sql>(registry.entry(MigrationVersion.parse("1")))
        assertEquals("CREATE TABLE items (id INT PRIMARY KEY);\n", entry.source.sql)
        assertEquals(MigrationChecksum.ofText(entry.source.sql), entry.migration.checksum)
    }

    @Test
    fun `the checksum of a file with delimiter commands covers its whole text`() {
        val registry = MigrationRegistry.build { sql("db/shift-mysql-delimiter") }
        val text =
            checkNotNull(javaClass.classLoader.getResourceAsStream("db/shift-mysql-delimiter/V1__delimiter.sql")) { "fixture missing" }
                .use { String(it.readBytes(), Charsets.UTF_8) }
        assertTrue("DELIMITER //" in text)
        assertEquals(MigrationChecksum.ofText(text), checksumOf(registry))
    }

    @Test
    fun `kotlin checksum is pinned`() {
        val registry = MigrationRegistry.build { kotlin("1", "create items") { } }
        val expected = "v1:32ec84fcd8397faebd364b974994a4241a6cd77e9c93a5014b7cb3cb7a1ab6b6"
        assertEquals(expected, checksumOf(registry).toString())
        assertEquals(MigrationChecksum.ofText("kotlin\n1\ncreate items"), checksumOf(registry))
    }

    @Test
    fun `kotlin checksum uses the version as written`() {
        val registry = MigrationRegistry.build { kotlin("2.0", "add things") { } }
        val expected = "v1:fc8c5a25b9fc4e366f39f654a82846c7e1f8c48674a30b0aef4d674061e11468"
        assertEquals(expected, checksumOf(registry).toString())
    }

    @Test
    fun `rejects a kotlin version equal to a sql version naming both origins`() {
        assertRejected("Duplicate migration version", "db/shift-registry/V1__create_items.sql", "Kotlin migration \"clash\"") {
            MigrationRegistry.build {
                sql("db/shift-registry")
                kotlin("1.0", "clash") { }
            }
        }
    }

    @Test
    fun `rejects a sql version equal to a kotlin version`() {
        assertRejected("db/shift-registry/V3__add_name.sql", "Kotlin migration \"first\"") {
            MigrationRegistry.build {
                kotlin("3", "first") { }
                sql("db/shift-registry")
            }
        }
    }

    @Test
    fun `rejects two kotlin migrations with equal versions`() {
        assertRejected("Kotlin migration \"one\"", "Kotlin migration \"two\"") {
            MigrationRegistry.build {
                kotlin("5", "one") { }
                kotlin("5.0", "two") { }
            }
        }
    }

    @Test
    fun `rejects equal versions in two sql locations`() {
        assertRejected("db/shift-registry/V1__create_items.sql", "db/shift-registry-b/V1.0__other.sql") {
            MigrationRegistry.build {
                sql("db/shift-registry")
                sql("db/shift-registry-b")
            }
        }
    }

    @Test
    fun `rejects the same location twice`() {
        val error =
            assertFailsWith<IllegalStateException> {
                MigrationRegistry.build {
                    sql("db/shift-registry")
                    sql("db/shift-registry/")
                }
            }
        assertTrue("db/shift-registry" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `a failed sql call changes nothing and the build goes on`() {
        val registry =
            MigrationRegistry.build {
                kotlin("3", "first") { }
                val clash = assertFailsWith<IllegalArgumentException> { sql("db/shift-registry") }
                assertTrue("Kotlin migration \"first\"" in clash.message.orEmpty(), clash.message)
                kotlin("1", "one") { }
                val again = assertFailsWith<IllegalArgumentException> { sql("db/shift-registry") }
                assertTrue("Kotlin migration \"one\"" in again.message.orEmpty(), again.message)
            }
        assertEquals(listOf("1", "3"), versions(registry))
        assertEquals(listOf("one", "first"), registry.entries.map { it.migration.description })
    }

    @Test
    fun `sql reads the location from the given class loader and escapes origins in errors`() {
        val temp = Files.createTempDirectory("shift-registry-test")
        try {
            val directory = temp.resolve("db/custom").createDirectories()
            directory.resolve("V1__café.sql").writeText("select 1;")
            URLClassLoader(arrayOf(temp.toUri().toURL()), null).use { loader ->
                val registry = MigrationRegistry.build { sql("db/custom", classLoader = loader) }
                assertEquals(listOf("1"), versions(registry))
                val clash =
                    assertFailsWith<IllegalArgumentException> {
                        MigrationRegistry.build {
                            sql("db/custom", classLoader = loader)
                            kotlin("1.0", "café") { }
                        }
                    }
                val message = clash.message.orEmpty()
                assertTrue("db/custom/V1__caf\\u00e9.sql" in message, message)
                assertTrue("Kotlin migration \"caf\\u00e9\"" in message, message)
                assertFalse('é' in message, message)
                assertFailsWith<IllegalArgumentException> { MigrationRegistry.build { sql("db/shift-registry", classLoader = loader) } }
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun `rejects invalid kotlin versions and descriptions`() {
        assertFailsWith<IllegalArgumentException> { MigrationRegistry.build { kotlin("one", "x") { } } }
        assertFailsWith<IllegalArgumentException> { MigrationRegistry.build { kotlin("1", " ") { } } }
    }

    @Test
    fun `rejects a missing sql location naming it`() {
        assertRejected("db/none") { MigrationRegistry.build { sql("db/none") } }
    }

    @Test
    fun `rejects a call after build`() {
        var captured: MigrationRegistryBuilder? = null
        MigrationRegistry.build { captured = this }
        val builder = assertNotNull(captured)
        assertFailsWith<IllegalStateException> { builder.kotlin("1", "late") { } }
        assertFailsWith<IllegalStateException> { builder.sql("db/shift-registry") }
    }

    @Test
    fun `an empty registry is valid`() {
        val registry = MigrationRegistry.build { }
        assertTrue(registry.migrationSet.migrations.isEmpty())
        assertTrue(registry.entries.isEmpty())
    }

    @Test
    fun `a kotlin body runs against an in-memory database`() {
        val database = Database.connect("jdbc:h2:mem:registry;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        val registry = MigrationRegistry.build { kotlin("1", "create items") { SchemaUtils.create(Items) } }
        val entry = assertIs<RegisteredMigration.Kotlin>(registry.entry(MigrationVersion.parse("1")))
        val count =
            transaction(database) {
                entry.body(this)
                exec("SELECT COUNT(*) FROM registry_items") { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        assertEquals(0, count)
    }

    @Test
    fun `the loading example is the one shown and it runs`() {
        // readme:loading
        val registry =
            MigrationRegistry.build {
                sql("db/migration")
                kotlin("2", "create items") { SchemaUtils.create(Items) }
            }
        // readme:end
        assertEquals(listOf("1", "2"), versions(registry))
        val database = Database.connect("jdbc:h2:mem:readme;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        val count =
            transaction(database) {
                val kotlinEntry = assertIs<RegisteredMigration.Kotlin>(registry.entry(MigrationVersion.parse("2")))
                kotlinEntry.body(this)
                exec("SELECT COUNT(*) FROM registry_items") { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        assertEquals(0, count)
    }

    @Test
    fun `a bad directive registers nothing and the builder still works`() {
        val registry =
            MigrationRegistry.build {
                assertRejected("db/shift-bad-directive/V1__bad.sql", "unknown directive", "-- shift:no-tx") {
                    sql("db/shift-bad-directive")
                }
                kotlin("1", "after") { }
                kotlin("2", "again") { }
            }
        assertEquals(listOf("1", "2"), versions(registry))
    }

    @Test
    fun `a directive file is not transactional and keeps the checksum of its text`() {
        val registry = MigrationRegistry.build { sql("db/shift-directive") }
        val plain = assertIs<RegisteredMigration.Sql>(registry.entry(MigrationVersion.parse("1")))
        val optedOut = assertIs<RegisteredMigration.Sql>(registry.entry(MigrationVersion.parse("2")))
        assertTrue(plain.transactional)
        assertFalse(optedOut.transactional)
        assertEquals(MigrationChecksum.ofText(optedOut.source.sql), optedOut.migration.checksum)
        assertEquals(MigrationChecksum.ofText(plain.source.sql), plain.migration.checksum)
    }

    @Test
    fun `kotlin without transaction has its own checksum and flag`() {
        val registry =
            MigrationRegistry.build {
                kotlin("1", "x") { }
                kotlinWithoutTransaction("2", "x") { }
            }
        val transactional = assertIs<RegisteredMigration.Kotlin>(registry.entry(MigrationVersion.parse("1")))
        val optedOut = assertIs<RegisteredMigration.Kotlin>(registry.entry(MigrationVersion.parse("2")))
        assertTrue(transactional.transactional)
        assertFalse(optedOut.transactional)
        assertEquals(MigrationChecksum.ofText("kotlin\n1\nx"), transactional.migration.checksum)
        assertEquals(MigrationChecksum.ofText("kotlin\n2\nx\nno-transaction"), optedOut.migration.checksum)
        assertEquals(MigrationKind.KOTLIN, optedOut.migration.kind)
    }

    @Test
    fun `rejects a version used by kotlin and kotlin without transaction`() {
        assertRejected("Duplicate migration version", "Kotlin migration \"two\"") {
            MigrationRegistry.build {
                kotlin("4", "one") { }
                kotlinWithoutTransaction("4.0", "two") { }
            }
        }
    }
}
