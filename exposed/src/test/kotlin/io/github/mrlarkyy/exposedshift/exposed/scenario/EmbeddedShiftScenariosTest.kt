package io.github.mrlarkyy.exposedshift.exposed.scenario

import io.github.mrlarkyy.exposedshift.exposed.dialect.MigrationDialects
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The shared scenarios on the embedded databases: SQLite (file, shared-cache memory) and H2 (memory, file). In-memory
 * SQLite has no migration lock, so it does not run the concurrent-runner scenario.
 */
class EmbeddedShiftScenariosTest : ShiftScenarios() {
    @TempDir
    lateinit var directory: Path

    private val h2Databases = CopyOnWriteArrayList<Database>()

    private val keepAlive = CopyOnWriteArrayList<Connection>()

    private fun sqliteSharedMemory(): Database {
        val url = "jdbc:sqlite:file:shift_${UUID.randomUUID()}?mode=memory&cache=shared"
        keepAlive.add(DriverManager.getConnection(url))
        return Database.connect(url, driver = "org.sqlite.JDBC")
    }

    private fun fileUrl(prefix: String): String = directory.resolve("${prefix}_${UUID.randomUUID()}").toString().replace('\\', '/')

    private fun sqliteFile(): Database = Database.connect("jdbc:sqlite:${fileUrl("sqlite")}.db", driver = "org.sqlite.JDBC")

    private fun h2(url: String): Database = Database.connect(url, driver = "org.h2.Driver").also { h2Databases.add(it) }

    private fun h2Memory(): Database = h2("jdbc:h2:mem:shift_${UUID.randomUUID()};DB_CLOSE_DELAY=-1")

    private fun h2File(): Database = h2("jdbc:h2:file:${fileUrl("h2")}")

    override fun targets(): List<ScenarioTarget> =
        listOf(
            ScenarioTarget("SQLite file", transactionalDdl = true, historyTablesTakeTurns = true, opener = ::sqliteFile),
            ScenarioTarget("SQLite shared memory", transactionalDdl = true, serialisedRunners = false, opener = ::sqliteSharedMemory),
            ScenarioTarget("H2 memory", transactionalDdl = false, opener = ::h2Memory),
            ScenarioTarget("H2 file", transactionalDdl = false, opener = ::h2File),
        )

    @Test
    fun `every target declares the transactional DDL of its dialect`() {
        for (target in targets()) {
            assertEquals(target.transactionalDdl, MigrationDialects.of(target.open()).transactionalDdl, target.name)
        }
    }

    @AfterAll
    fun release() {
        h2Databases.forEach { database -> runCatching { transaction(database) { exec("SHUTDOWN") } } }
        keepAlive.forEach { connection -> runCatching { connection.close() } }
    }
}
