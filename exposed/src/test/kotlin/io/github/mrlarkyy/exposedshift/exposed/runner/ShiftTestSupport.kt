package io.github.mrlarkyy.exposedshift.exposed.runner

import io.github.mrlarkyy.exposedshift.core.history.HistoryEntry
import io.github.mrlarkyy.exposedshift.core.migration.Migration
import io.github.mrlarkyy.exposedshift.core.migration.MigrationVersion
import io.github.mrlarkyy.exposedshift.exposed.history.HistoryTableName
import io.github.mrlarkyy.exposedshift.exposed.history.SchemaHistory
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistryBuilder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.exists
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata

internal object ShiftTestSupport {
    object Things : Table("things") {
        val id = integer("id")
    }

    fun v(text: String): MigrationVersion = MigrationVersion.parse(text)

    fun history(
        database: Database,
        table: HistoryTableName = HistoryTableName.DEFAULT,
    ): List<HistoryEntry> = transaction(database) { SchemaHistory(table).readAll() }

    fun historyTableExists(
        database: Database,
        table: HistoryTableName = HistoryTableName.DEFAULT,
    ): Boolean = transaction(database) { SchemaHistory(table).exists() }

    /** Whether `things` exists now: Exposed caches table names per [Database], so the cache is cleared first. */
    fun thingsExist(database: Database): Boolean =
        transaction(database) {
            currentDialectMetadata.resetCaches()
            Things.exists()
        }

    fun thingCount(database: Database): Long = transaction(database) { Things.selectAll().count() }

    fun versions(migrations: List<Migration>): List<String> = migrations.map { it.version.toString() }

    /** A registry of Kotlin migrations that only count how often each body ran; none changes the schema. */
    fun registry(
        vararg versions: String,
        configure: MigrationRegistryBuilder.() -> Unit = {},
    ): MigrationRegistry =
        MigrationRegistry.build {
            versions.forEach { kotlin(it, "migration $it") {} }
            configure()
        }
}
