package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.registry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShiftConfigTest {
    private val database = newDatabase()
    private val registry = registry("1")

    @Test
    fun `an invalid history table name is refused`() {
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { historyTable = "Bad-Name" } }
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { historyTable = "" } }
    }

    @Test
    fun `a schema-qualified history table name is accepted when configuring`() {
        Shift.configure(database, registry) { historyTable = "audit.schema_history" }
        Shift.configure(database, registry) { historyTable = "_a.b" }
    }

    @Test
    fun `an invalid qualified history table name is refused before any SQL runs`() {
        val unreachable = Database.connect("jdbc:h2:tcp://127.0.0.1:1/none", driver = "org.h2.Driver")
        listOf("a.b.c", ".t", "s.", "a..b", "A.b", "a;x.b", "1a.b", "a.b;", "\"a\".b").forEach { name ->
            val error =
                assertFailsWith<IllegalArgumentException>(name) {
                    Shift.configure(unreachable, registry) { historyTable = name }
                }
            assertFalse(error.message.orEmpty().contains(name), error.message)
        }
    }

    @Test
    fun `an invalid applied-by text is refused`() {
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { appliedBy = " " } }
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { appliedBy = "line\nbreak" } }
    }

    @Test
    fun `an invalid baseline is refused`() {
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { baseline("not a version") } }
        assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { baseline("1", "") } }
    }

    @Test
    fun `the builder is closed after configure`() {
        lateinit var captured: ShiftConfigBuilder
        Shift.configure(database, registry) { captured = this }
        assertFailsWith<IllegalStateException> { captured.baseline("1") }
        assertFailsWith<IllegalStateException> { captured.historyTable = "other" }
        assertFailsWith<IllegalStateException> { captured.appliedBy = "other" }
    }

    @Test
    fun `the lock timeout defaults to five minutes`() {
        var seen: Duration? = null
        Shift.configure(database, registry) { seen = lockTimeout }
        assertEquals(Duration.ofMinutes(5), seen)
    }

    @Test
    fun `a lock timeout outside zero to 24 hours is refused`() {
        val invalid = listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofHours(24).plusNanos(1), Duration.ofSeconds(Long.MAX_VALUE))
        invalid.forEach { timeout ->
            val error = assertFailsWith<IllegalArgumentException> { Shift.configure(database, registry) { lockTimeout = timeout } }
            assertTrue(checkNotNull(error.message).startsWith("Invalid lockTimeout: "), error.message)
        }
        Shift.configure(database, registry) { lockTimeout = Duration.ofHours(24) }
        Shift.configure(database, registry) { lockTimeout = Duration.ofNanos(1) }
    }

    @Test
    fun `the lock timeout cannot be set after configure`() {
        lateinit var captured: ShiftConfigBuilder
        Shift.configure(database, registry) { captured = this }
        assertFailsWith<IllegalStateException> { captured.lockTimeout = Duration.ofSeconds(1) }
    }

    @Test
    fun `a custom history table and applied-by text are used`() {
        Shift
            .configure(database, registry) {
                historyTable = "my_history"
                appliedBy = "deploy"
            }.migrate()
        val rows = history(database, HistoryTableName.of("my_history"))
        assertEquals(listOf("deploy"), rows.map { it.appliedBy })
        assertFalse(transaction(database) { Table("schema_history").exists() })
    }

    @Test
    fun `the default history table is schema_history`() {
        Shift.configure(database, registry).migrate()
        assertTrue(transaction(database) { Table("schema_history").exists() })
    }
}
