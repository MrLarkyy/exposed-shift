package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.ReadmeSupport
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ShiftReadmeTest {
    private object Items : Table("items") {
        val id = integer("id")
    }

    private object Users : Table("users") {
        val id = integer("id")
    }

    @Test
    fun `the quick start is the one shown and it runs`() {
        assertTrue(QUICK_START in ReadmeSupport.readme(), "README.md does not contain the tested quick start")
        val database = newDatabase()

        val registry = MigrationRegistry.build { sql("db/migration") }
        val result = Shift.configure(database, registry).migrate()
        println("Applied ${result.applied.size} migrations")

        assertEquals(listOf("1"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { Users.exists() })
    }

    @Test
    fun `the baseline example is the one shown and it runs`() {
        assertTrue(BASELINE_EXAMPLE in ReadmeSupport.readme(), "README.md does not contain the tested baseline example")
        val database = newDatabase()
        transaction(database) { SchemaUtils.create(Users) }

        val registry =
            MigrationRegistry.build {
                sql("db/migration")
                kotlin("2", "create items") { SchemaUtils.create(Items) }
            }
        val shift = Shift.configure(database, registry) { baseline("1", "schema created by hand") }
        val result = shift.migrate()

        assertTrue(result.baselineRecorded)
        assertEquals(listOf("1"), result.ignoredBelowBaseline.map { it.version.toString() })
        assertEquals(listOf("2"), result.applied.map { it.version.toString() })
        assertTrue(transaction(database) { Items.exists() })
    }

    @Test
    fun `the repair example is the one shown and it runs`() {
        assertTrue(REPAIR_EXAMPLE in ReadmeSupport.readme(), "README.md does not contain the tested repair example")
        val database = newDatabase()
        val failing = AtomicBoolean(true)
        val registry =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "flaky") { if (failing.get()) error("body failed") }
            }
        assertFailsWith<MigrationFailedException> { Shift.configure(database, registry).migrate() }
        failing.set(false)

        val shift = Shift.configure(database, registry)
        shift.repair("2")
        val result = shift.migrate()

        assertEquals(listOf("2"), result.applied.map { it.version.toString() })
    }

    private companion object {
        const val REPAIR_EXAMPLE =
            "val shift = Shift.configure(database, registry)\n" +
                "shift.repair(\"2\")\n" +
                "val result = shift.migrate()\n"

        const val QUICK_START =
            "val registry = MigrationRegistry.build { sql(\"db/migration\") }\n" +
                "val result = Shift.configure(database, registry).migrate()\n" +
                "println(\"Applied \${result.applied.size} migrations\")\n"

        const val BASELINE_EXAMPLE =
            "val registry =\n" +
                "    MigrationRegistry.build {\n" +
                "        sql(\"db/migration\")\n" +
                "        kotlin(\"2\", \"create items\") { SchemaUtils.create(Items) }\n" +
                "    }\n" +
                "val shift = Shift.configure(database, registry) { baseline(\"1\", \"schema created by hand\") }\n" +
                "val result = shift.migrate()\n"
    }
}
