package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTestSupport.newDatabase
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.history
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftTestSupport.registry
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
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
