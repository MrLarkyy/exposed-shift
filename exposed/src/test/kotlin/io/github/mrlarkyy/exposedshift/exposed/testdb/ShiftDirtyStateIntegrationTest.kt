package io.github.mrlarkyy.exposedshift.exposed.testdb

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationFailedException
import io.github.mrlarkyy.exposedshift.exposed.runner.MigrationValidationException
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("integration")
class ShiftDirtyStateIntegrationTest {
    @TempDir
    lateinit var workDir: Path

    private class Case(
        val database: Database,
        val historyTable: String,
        val table: String,
    ) {
        val runs = AtomicInteger()

        fun registry(failing: Boolean = true) =
            MigrationRegistry.build {
                kotlin("1", "first") {}
                kotlin("2", "creates a table then fails") {
                    runs.incrementAndGet()
                    exec("CREATE TABLE $table (id INT)")
                    if (failing) error("body failed")
                }
            }

        fun shift(failing: Boolean = true) = Shift.configure(database, registry(failing)) { historyTable = this@Case.historyTable }

        fun tableExists(): Boolean {
            val target = object : Table(table) {}
            return transaction(database) { target.exists() }
        }

        fun history() = ShiftTestSupport.history(database, HistoryTableName.of(historyTable))
    }

    private fun case(kind: TestDatabase): Case {
        val suffix = java.lang.Long.toHexString(UUID.randomUUID().mostSignificantBits)
        return Case(TestDatabases.connect(kind, workDir), "hist_$suffix", "t_a_$suffix")
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["MYSQL", "MARIADB"])
    fun `a half-applied migration stays failed, blocks the run and is repaired by hand`(kind: TestDatabase) {
        val case = case(kind)
        assertFailsWith<MigrationFailedException> { case.shift().migrate() }
        assertTrue(case.tableExists())
        assertEquals(listOf(true, false), case.history().map { it.success })

        val refused = assertFailsWith<MigrationValidationException> { case.shift().migrate() }
        assertTrue("2" in checkNotNull(refused.message))
        assertEquals(1, case.runs.get())

        transaction(case.database) { exec("DROP TABLE ${case.table}") }
        case.shift().repair("2")
        case.shift(failing = false).migrate()

        assertEquals(2, case.runs.get())
        assertEquals(listOf(true, true), case.history().map { it.success })
        assertEquals(listOf(1, 2), case.history().map { it.installedRank })
    }

    @ParameterizedTest
    @EnumSource(value = TestDatabase::class, names = ["POSTGRESQL"])
    fun `a failure on a transactional dialect leaves no table and no row and the run is retried`(kind: TestDatabase) {
        val case = case(kind)
        assertFailsWith<MigrationFailedException> { case.shift().migrate() }
        assertFalse(case.tableExists())
        assertEquals(listOf(true), case.history().map { it.success })

        assertFailsWith<MigrationFailedException> { case.shift().migrate() }
        assertEquals(2, case.runs.get())
        case.shift(failing = false).migrate()
        assertEquals(listOf(true, true), case.history().map { it.success })
    }
}
